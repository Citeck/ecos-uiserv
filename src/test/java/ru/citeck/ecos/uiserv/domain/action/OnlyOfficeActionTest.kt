package ru.citeck.ecos.uiserv.domain.action

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import ru.citeck.ecos.commons.json.Json
import ru.citeck.ecos.records3.RecordsServiceFactory
import ru.citeck.ecos.records3.record.atts.dto.RecordAtts
import ru.citeck.ecos.uiserv.domain.action.dto.ActionDto
import ru.citeck.ecos.uiserv.domain.evaluator.RecordEvaluatorServiceImpl

class OnlyOfficeActionTest {

    @Test
    fun pdfEditingRequiresOnlyOfficeModule() {
        val resource = requireNotNull(javaClass.getResource("/eapps/artifacts/ui/action/edit-in-onlyoffice.json"))
        val action = Json.mapper.readNotNull(resource.readText(), ActionDto::class.java)
        val evaluators = RecordEvaluatorServiceImpl()
        evaluators.setRecordsServiceFactory(RecordsServiceFactory())
        val module = evaluators.getRequiredMetaAttributes(action.evaluator).keys.single {
            it.contains("onlyoffice-integration-platform-jar")
        }
        val file = RecordAtts("alfresco/@test").apply {
            setAtt("_content.mimetype?str", "application/pdf")
            setAtt(module, false)
        }

        assertThat(evaluators.evaluateWithMeta(action.evaluator, file)).isFalse()
        file.setAtt(module, true)
        assertThat(evaluators.evaluateWithMeta(action.evaluator, file)).isTrue()
        file.setAtt("_content.mimetype?str", "image/png")
        assertThat(evaluators.evaluateWithMeta(action.evaluator, file)).isFalse()
    }
}
