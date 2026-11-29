package com.cruiseportal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Checks the field that a Bean Validation error reports (ARC-12.1). */
class RequestValidationTests {
    record Item(String sessionDate, String mealPeriod) {}

    record Identity(String fullName, String dateOfBirth) {}

    record Sample(String mutationId, Identity identity, List<Item> items, Long expectedRevision) {}

    @Test
    void reportsTheFirstInvalidFieldInDeclarationOrder() {
        assertThat(RequestValidation.firstInvalidField(Sample.class, List.of("expectedRevision", "mutationId")))
                .isEqualTo("mutationId");
        assertThat(RequestValidation.firstInvalidField(Sample.class, List.of("expectedRevision", "items[2].mealPeriod")))
                .isEqualTo("items");
    }

    @Test
    void nestedFieldsFollowThePositionOfTheirParent() {
        assertThat(RequestValidation.firstInvalidField(Sample.class,
                List.of("items[0].sessionDate", "identity.dateOfBirth", "identity.fullName")))
                .isEqualTo("identity.fullName");
        assertThat(RequestValidation.firstInvalidField(Sample.class, List.of("expectedRevision", "identity.dateOfBirth")))
                .isEqualTo("identity.dateOfBirth");
    }

    @Test
    void unknownFieldsSortLastAndNoFieldGivesNull() {
        assertThat(RequestValidation.firstInvalidField(Sample.class, List.of("unknown", "expectedRevision")))
                .isEqualTo("expectedRevision");
        assertThat(RequestValidation.firstInvalidField(Sample.class, List.of())).isNull();
    }
}
