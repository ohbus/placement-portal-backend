package com.subhrodip.placementportal.finance;

import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

@Singleton
final class FinanceAccountingDelivery {
    private final FinanceService service;
    private final DataSource dataSource;

    FinanceAccountingDelivery(FinanceService service, DataSource dataSource) {
        this.service = service;
        this.dataSource = dataSource;
    }

    @Scheduled(fixedDelay = "30s", initialDelay = "30s")
    void deliver() {
        service.deliverOutbox((event, institution, demand, action, correlationId, traceparent) -> {
            try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(
                    "insert into finance_accounting_projection(event_id,institution_id,demand_id,action,correlation_id,traceparent) values (?,?,?,?,?,?) on conflict (event_id) do nothing")) {
                s.setObject(1,event); s.setObject(2,institution); s.setObject(3,demand); s.setString(4,action);
                s.setObject(5, correlationId); s.setString(6, traceparent); s.executeUpdate();
            } catch (SQLException failure) {
                throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE);
            }
        });
    }
}
