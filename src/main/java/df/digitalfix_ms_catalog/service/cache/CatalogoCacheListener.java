package df.digitalfix_ms_catalog.service.cache;

import jakarta.persistence.PostPersist;
import jakarta.persistence.PostRemove;
import jakarta.persistence.PostUpdate;
import org.springframework.context.annotation.Lazy;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Invalida {@link CatalogoEnCache} cuando Hibernate escribe un Repuesto o un Proveedor. Se engancha
 * en la entidad y no en cada servicio, así ningún camino de escritura (CRUD, stock, servicios) puede
 * olvidarse de limpiar la copia. Spring crea el listener (SpringBeanContainer de Hibernate), por eso
 * puede recibir la caché en el constructor.
 */
public class CatalogoCacheListener {

    private final CatalogoEnCache cache;

    // @Lazy rompe un ciclo al arrancar: Hibernate crea este listener mientras construye el
    // EntityManagerFactory, y la caché necesita el repositorio, que a su vez necesita ese factory.
    public CatalogoCacheListener(@Lazy CatalogoEnCache cache) {
        this.cache = cache;
    }

    @PostPersist
    @PostUpdate
    @PostRemove
    void alEscribir(Object entidad) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            cache.invalidar();
            return;
        }
        // Si la transacción se revierte, la base no cambió y la copia sigue siendo válida.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                cache.invalidar();
            }
        });
    }
}
