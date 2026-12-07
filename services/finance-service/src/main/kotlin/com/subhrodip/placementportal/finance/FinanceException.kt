package com.subhrodip.placementportal.finance

class FinanceException(val error: FinanceError) : RuntimeException(error.name) {
    fun error() = error
}
