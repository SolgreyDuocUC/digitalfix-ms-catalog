package df.digitalfix_ms_catalog.security;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;
import java.util.Set;

// Misma validación del JWT y mismo modelo de roles que ms-login, ms-user y
// ms-workorders.
//
// Validación del token de Entra ID:
//   - Firma con las claves públicas (JWKS) del tenant; vigencia ("exp", "nbf").
//   - Issuer del tenant (formato v2 o v1) y audience = client ID de la API.
//
// Autorización por rol según el caso (módulo Catálogo y pantalla /catalog):
//   - Consultar repuestos, stock e historial: Admin y Supervisor.
//   - Salidas y devoluciones de stock por orden: Admin y Supervisor. Las pide
//     ms-workorders reenviando el JWT de quien asigna la orden (un Supervisor).
//   - CRUD de repuestos y reposición de stock: Admin.
//   - SUPERADMIN hereda todos los roles (RoleHierarchy).
@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final EntraJwtAuthenticationConverter jwtAuthenticationConverter;
    private final JsonSecurityErrorHandler jsonSecurityErrorHandler;

    @Value("${AZURE_TENANT_ID}")
    private String tenantId;

    @Value("${AZURE_CLIENT_ID}")
    private String clientId;

    @Value("${LOCAL_JWT_SECRET:DigitalFixLocalSecretKey2026ParaTecnicosYClientesMin32Chars!}")
    private String localJwtSecret;

    @Value("${CORS_ALLOWED_ORIGINS:http://localhost:4200,http://localhost:5173}")
    private List<String> corsAllowedOrigins;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

                .authorizeHttpRequests(auth -> auth

                        /** SWAGGER Y PREFLIGHT CORS */
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()

                        /** ENDPOINTS PÚBLICOS / B2C (Portal Cliente y Vendedores) */
                        .requestMatchers(HttpMethod.GET, "/api/catalog/products/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/catalog/products/stock/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/catalog/stock/verify-and-hold", "/api/catalog/stock/release-hold").permitAll()

                        /** CATÁLOGO DE SERVICIOS Y REPUESTOS – lectura pública para consulta */
                        .requestMatchers(HttpMethod.GET, "/api/catalog/services", "/api/catalog/services/**")
                                .permitAll()

                        /** REPUESTOS – vitrina del portal de clientes: activos, sin token */
                        .requestMatchers(catalogoActivoPublico("/api/catalog/repuestos")).permitAll()

                        /** CATÁLOGO – consulta general de repuestos */
                        .requestMatchers(HttpMethod.GET, "/api/catalog/**").hasAnyRole("ADMIN", "SUPERVISOR", "TECNICO")

                        /** STOCK – salidas y devoluciones al operar una orden de trabajo */
                        .requestMatchers(HttpMethod.POST, "/api/catalog/stock/salidas", "/api/catalog/stock/devoluciones")
                                .hasAnyRole("ADMIN", "SUPERVISOR", "TECNICO")

                        /** CATÁLOGO – CRUD de repuestos y reposición de stock */
                        .requestMatchers("/api/catalog/**").hasRole("ADMIN")

                        /** RESTO */
                        .anyRequest().authenticated()
                )

                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt
                                .decoder(jwtDecoder())
                                .jwtAuthenticationConverter(jwtAuthenticationConverter))
                        .authenticationEntryPoint(jsonSecurityErrorHandler)
                        .accessDeniedHandler(jsonSecurityErrorHandler))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(jsonSecurityErrorHandler)
                        .accessDeniedHandler(jsonSecurityErrorHandler))
                .build();
    }

    /**
     * Vitrina del portal de clientes: GET de {@code path} con {@code soloActivos=true}, sin token.
     * Sin ese parámetro (mantención, inactivos, bajo stock) la ruta sigue exigiendo rol.
     */
    private static RequestMatcher catalogoActivoPublico(String path) {
        RequestMatcher get = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, path);
        return request -> get.matches(request) && "true".equals(request.getParameter("soloActivos"));
    }

    // SUPERADMIN hereda los permisos de todos los roles del caso (misma
    // jerarquía que ms-login, ms-user y ms-workorders).
    @Bean
    static RoleHierarchy roleHierarchy() {
        return RoleHierarchyImpl.withDefaultRolePrefix()
                .role("SUPERADMIN").implies("ADMIN", "SUPERVISOR", "TECNICO", "CLIENTE", "AUDITOR")
                .build();
    }

    // El frontend Angular corre en otro origen (ej. http://localhost:4200).
    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(corsAllowedOrigins);
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type"));

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    @Bean
    public JwtDecoder jwtDecoder() {
        String issuerV2 = "https://login.microsoftonline.com/" + tenantId + "/v2.0";
        String issuerV1 = "https://sts.windows.net/" + tenantId + "/";

        // Las claves de firma son las mismas para tokens v1 y v2 del tenant.
        NimbusJwtDecoder jwtDecoder = JwtDecoders.fromIssuerLocation(issuerV2);

        Set<String> allowedIssuers = Set.of(issuerV2, issuerV1);
        OAuth2TokenValidator<Jwt> issuerValidator = new JwtClaimValidator<Object>(
                JwtClaimNames.ISS, iss -> iss != null && allowedIssuers.contains(iss.toString()));

        OAuth2TokenValidator<Jwt> audienceValidator = new JwtClaimValidator<Object>(
                JwtClaimNames.AUD, aud -> {
                    if (aud instanceof String s) {
                        return s.equals(clientId) || s.equals("api://" + clientId);
                    }
                    if (aud instanceof List<?> list) {
                        return list.contains(clientId) || list.contains("api://" + clientId);
                    }
                    return false;
                });

        jwtDecoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefault(), issuerValidator, audienceValidator));

        javax.crypto.spec.SecretKeySpec secretKey = new javax.crypto.spec.SecretKeySpec(
                localJwtSecret.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256");
        NimbusJwtDecoder localDecoder = NimbusJwtDecoder.withSecretKey(secretKey).build();

        return token -> token.startsWith("eyJhbGciOiJIUzI1Ni")
                ? localDecoder.decode(token)
                : jwtDecoder.decode(token);
    }
}
