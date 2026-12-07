package com.subhrodip.placementportal.finance

import io.micronaut.scheduling.annotation.Scheduled
import jakarta.inject.Singleton
import java.sql.SQLException

@Singleton
internal class FinanceAccountingDelivery(
    private val service: FinanceService,
) {
    @Scheduled(fixedDelay = "30s", initialDelay = "30s")
    fun deliver() {
        service.deliverOutbox { connection, event, institution, demand, action, correlationId, traceparent ->
            try {
                connection.prepareStatement(
                    "insert into finance_accounting_projection(event_id,institution_id,demand_id,action,correlation_id,traceparent) values (?,?,?,?,?,?) on conflict (event_id) do nothing",
                ).use { statement ->
                    statement.setObject(1, event)
                    statement.setObject(2, institution)
                    statement.setObject(3, demand)
                    statement.setString(4, action)
                    statement.setObject(5, correlationId)
                    statement.setString(6, traceparent)
                    statement.executeUpdate()
                }
            } catch (_: SQLException) {
                throw FinanceException(FinanceError.STORAGE_UNAVAILABLE)
            }
        }
    }
}
