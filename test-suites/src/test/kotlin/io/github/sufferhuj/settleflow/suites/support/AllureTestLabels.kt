package io.github.sufferhuj.settleflow.suites.support

import io.qameta.allure.Allure

data object AllureTestLabels {
    fun layer(layer: String) {
        Allure.label("layer", layer)
    }
}
