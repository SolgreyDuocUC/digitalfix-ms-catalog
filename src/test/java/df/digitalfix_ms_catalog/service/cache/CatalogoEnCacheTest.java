package df.digitalfix_ms_catalog.service.cache;

import df.digitalfix_ms_catalog.model.enums.UnidadMedida;
import df.digitalfix_ms_catalog.model.repuesto.Repuesto;
import df.digitalfix_ms_catalog.repository.RepuestoRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/**
 * Cuándo la copia del catálogo se reutiliza y cuándo se descarta. Lo importante es que nunca
 * quede sirviendo datos viejos después de un cambio confirmado.
 */
class CatalogoEnCacheTest {

    private final RepuestoRepository repuestoRepository = mock(RepuestoRepository.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);

    private CatalogoEnCache cache;
    private CatalogoCacheListener listener;

    @BeforeEach
    void setUp() {
        cache = new CatalogoEnCache(repuestoRepository, transactionManager, Duration.ofMinutes(1));
        listener = new CatalogoCacheListener(cache);
        when(repuestoRepository.findAllByOrderByNombreAsc()).thenReturn(List.of(repuesto(1L, "Cable", 5)));
    }

    @AfterEach
    void limpiarTransaccionSimulada() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(false);
    }

    @Test
    void segundaLecturaNoVuelveALaBaseDeDatos() {
        cache.repuestos();
        cache.repuestos();

        verify(repuestoRepository, times(1)).findAllByOrderByNombreAsc();
    }

    @Test
    void escrituraConfirmadaDescartaLaCopia() {
        cache.repuestos();

        simularCommit(() -> listener.alEscribir(new Object()));
        when(repuestoRepository.findAllByOrderByNombreAsc()).thenReturn(List.of(repuesto(1L, "Cable", 2)));

        assertThat(cache.repuestos()).singleElement()
                .satisfies(r -> assertThat(r.repuesto().stockDisponible()).isEqualTo(2));
        verify(repuestoRepository, times(2)).findAllByOrderByNombreAsc();
    }

    @Test
    void escrituraSinConfirmarNoDescartaLaCopia() {
        cache.repuestos();

        TransactionSynchronizationManager.initSynchronization();
        listener.alEscribir(new Object());
        // La transacción sigue abierta (o se revierte): la base no cambió todavía.
        cache.repuestos();

        verify(repuestoRepository, times(1)).findAllByOrderByNombreAsc();
    }

    @Test
    void escrituraFueraDeTransaccionDescartaLaCopiaDeInmediato() {
        cache.repuestos();

        listener.alEscribir(new Object());
        cache.repuestos();

        verify(repuestoRepository, times(2)).findAllByOrderByNombreAsc();
    }

    @Test
    void cargaQueTerminaDespuesDeUnaInvalidacionNoSeGuarda() {
        // Mientras se lee la tabla, otra petición confirma un cambio de stock.
        when(repuestoRepository.findAllByOrderByNombreAsc()).thenAnswer(inv -> {
            cache.invalidar();
            return List.of(repuesto(1L, "Cable", 5));
        });
        cache.repuestos();

        when(repuestoRepository.findAllByOrderByNombreAsc()).thenReturn(List.of(repuesto(1L, "Cable", 2)));

        assertThat(cache.repuestos().getFirst().repuesto().stockDisponible()).isEqualTo(2);
    }

    @Test
    void lecturaDentroDeUnaTransaccionDeEscrituraNoSeGuarda() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(false);
        cache.repuestos();
        TransactionSynchronizationManager.setActualTransactionActive(false);

        cache.repuestos();

        verify(repuestoRepository, times(2)).findAllByOrderByNombreAsc();
    }

    @Test
    void copiaVencidaSeVuelveACargar() {
        cache = new CatalogoEnCache(repuestoRepository, transactionManager, Duration.ZERO);

        cache.repuestos();
        cache.repuestos();

        verify(repuestoRepository, times(2)).findAllByOrderByNombreAsc();
    }

    private static void simularCommit(Runnable dentroDeLaTransaccion) {
        TransactionSynchronizationManager.initSynchronization();
        dentroDeLaTransaccion.run();
        List<TransactionSynchronization> pendientes = TransactionSynchronizationManager.getSynchronizations();
        TransactionSynchronizationManager.clearSynchronization();
        pendientes.forEach(TransactionSynchronization::afterCommit);
    }

    private static Repuesto repuesto(Long id, String nombre, int stock) {
        Repuesto r = new Repuesto("REP-000" + id, nombre, "Desc", UnidadMedida.UNIDAD, new BigDecimal("1000"), 1);
        ReflectionTestUtils.setField(r, "idRepuesto", id);
        if (stock > 0) {
            r.registrarEntrada(stock, "Stock inicial", "admin");
        }
        return r;
    }
}
