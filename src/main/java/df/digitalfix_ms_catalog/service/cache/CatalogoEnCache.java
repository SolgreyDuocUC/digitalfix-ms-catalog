package df.digitalfix_ms_catalog.service.cache;

import df.digitalfix_ms_catalog.repository.RepuestoRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Copia en memoria de todos los repuestos (con su proveedor) para los listados del panel y del portal.
 * Cada consulta a Oracle Autonomous cruza la red, así que leer la tabla completa en cada listado era
 * la parte más lenta de estas pantallas; con la copia, un listado ya no toca la base de datos.
 *
 * <p>Cómo se mantiene al día:
 * <ul>
 *   <li>Cualquier alta, cambio o baja de REPUESTO o PROVEEDOR hecha por este servicio (incluido cada
 *   movimiento de stock) la invalida al confirmarse la transacción ({@link CatalogoCacheListener}).
 *   No antes del commit: otra petición recargaría los datos viejos que aún no se confirman.</li>
 *   <li>Una carga que empezó antes de una invalidación no se guarda (contador {@code version}): una
 *   lectura lenta que terminó después del commit no vuelve a dejar datos viejos en la copia.</li>
 *   <li>Lo leído dentro de una transacción de escritura no se guarda: podría incluir cambios que
 *   después se revierten.</li>
 *   <li>El TTL es solo la red de seguridad para cambios hechos fuera de este servicio
 *   (ms-workorders también edita PROVEEDOR, scripts SQL).</li>
 * </ul>
 * La copia es por instancia: si ms-catalog llega a correr con más de una réplica, cada una invalida
 * solo la suya y las demás quedan al día recién al vencer el TTL.
 */
@Component
public class CatalogoEnCache {

    private record Foto(List<RepuestoEnCache> repuestos, Instant venceEn) {
    }

    private final RepuestoRepository repuestoRepository;
    private final TransactionTemplate soloLectura;
    private final Duration ttl;

    // version y foto se leen y cambian juntas bajo el candado de esta instancia.
    private long version;
    private volatile Foto foto;

    public CatalogoEnCache(RepuestoRepository repuestoRepository,
                           PlatformTransactionManager transactionManager,
                           @Value("${digitalfix.cache.catalogo.ttl:PT60S}") Duration ttl) {
        this.repuestoRepository = repuestoRepository;
        this.soloLectura = new TransactionTemplate(transactionManager);
        this.soloLectura.setReadOnly(true);
        this.ttl = ttl;
    }

    /** Todos los repuestos (activos e inactivos) ordenados por nombre. */
    public List<RepuestoEnCache> repuestos() {
        Foto actual = foto;
        if (actual != null && Instant.now().isBefore(actual.venceEn())) {
            return actual.repuestos();
        }

        long versionAlCargar = versionActual();
        boolean sePuedeGuardar = !dentroDeTransaccionDeEscritura();
        List<RepuestoEnCache> cargados = soloLectura.execute(estado -> repuestoRepository.findAllByOrderByNombreAsc()
                .stream()
                .map(RepuestoEnCache::from)
                .toList());

        if (sePuedeGuardar) {
            guardarSiSigueVigente(new Foto(cargados, Instant.now().plus(ttl)), versionAlCargar);
        }
        return cargados;
    }

    /** Descarta la copia: la próxima lectura vuelve a la base de datos. */
    public synchronized void invalidar() {
        version++;
        foto = null;
    }

    private synchronized long versionActual() {
        return version;
    }

    private synchronized void guardarSiSigueVigente(Foto nueva, long versionAlCargar) {
        if (version == versionAlCargar) {
            foto = nueva;
        }
    }

    private static boolean dentroDeTransaccionDeEscritura() {
        return TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly();
    }
}
