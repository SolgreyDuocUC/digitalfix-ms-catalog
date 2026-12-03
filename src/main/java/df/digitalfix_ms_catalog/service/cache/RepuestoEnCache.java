package df.digitalfix_ms_catalog.service.cache;

import df.digitalfix_ms_catalog.dto.b2c.ProductoCatalogoDTO;
import df.digitalfix_ms_catalog.dto.repuesto.RepuestoResponse;
import df.digitalfix_ms_catalog.dto.service.CatalogServiceResponse;
import df.digitalfix_ms_catalog.model.repuesto.Repuesto;

/**
 * Un repuesto ya convertido a las tres vistas que se listan (panel, servicios y portal B2C).
 * Se guardan DTO inmutables y no la entidad: una entidad JPA en caché se podría modificar por
 * error fuera de su sesión y dejaría de reflejar la base de datos.
 */
public record RepuestoEnCache(
        RepuestoResponse repuesto,
        CatalogServiceResponse servicio,
        ProductoCatalogoDTO producto
) {
    public static RepuestoEnCache from(Repuesto r) {
        return new RepuestoEnCache(RepuestoResponse.from(r), CatalogServiceResponse.from(r), ProductoCatalogoDTO.from(r));
    }

    public boolean activo() {
        return repuesto.activo();
    }
}
