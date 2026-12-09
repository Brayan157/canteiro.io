package com.renovar.canteiro.io.customers.api.request;

import jakarta.validation.constraints.Size;

public record FinalCustomerStatusUpdateRequest(@Size(max = 1000) String justification) {
}
