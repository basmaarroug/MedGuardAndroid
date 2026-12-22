package com.medguard.ai.accessibility;

import static org.junit.Assert.assertTrue;

import com.medguard.ai.model.AnalysisResponse;
import com.medguard.ai.model.AnalysisResponse.InteractionAlert;
import com.medguard.ai.model.AnalysisResponse.MedicationScheduleItem;
import java.util.Arrays;
import org.junit.Test;

public class SummarySpeechHelperTest {

    @Test
    public void buildSpokenSummary_prioritizesScoreCriticalAlertsThenSchedule() {
        AnalysisResponse response = new AnalysisResponse();
        response.safetyScore = 35;
        response.safetyLevel = "DANGER";

        InteractionAlert lowAlert = new InteractionAlert();
        lowAlert.severity = "LOW";
        lowAlert.interactionType = "METABOLIC";
        lowAlert.title = "Mild Interaction";
        lowAlert.recommendation = "Monitor.";

        InteractionAlert highAlert = new InteractionAlert();
        highAlert.severity = "HIGH";
        highAlert.interactionType = "PHARMACODYNAMIC";
        highAlert.title = "Warfarin + Ibuprofen Interaction";
        highAlert.description = "Severe bleeding risk.";
        highAlert.recommendation = "Contact physician.";

        InteractionAlert overdoseAlert = new InteractionAlert();
        overdoseAlert.severity = "HIGH";
        overdoseAlert.interactionType = "OVERDOSE";
        overdoseAlert.title = "Paracetamol Overdose";
        overdoseAlert.recommendation = "Do not combine.";

        response.alerts = Arrays.asList(lowAlert, highAlert, overdoseAlert);

        MedicationScheduleItem noon = new MedicationScheduleItem();
        noon.scheduledTime = "12:00";
        noon.medicationName = "Tardyferon";
        noon.dosage = "80 mg";
        noon.wasShifted = true;
        noon.shiftReason = "4-hour spacing";

        MedicationScheduleItem morning = new MedicationScheduleItem();
        morning.scheduledTime = "08:00";
        morning.medicationName = "Levothyrox";
        morning.dosage = "75 mcg";

        response.schedule = Arrays.asList(noon, morning);

        String spoken = SummarySpeechHelper.buildSpokenSummary(response);

        int scoreIdx = spoken.indexOf("35 out of 100");
        int overdoseIdx = spoken.indexOf("Paracetamol Overdose");
        int highIdx = spoken.indexOf("Warfarin + Ibuprofen Interaction");
        int lowIdx = spoken.indexOf("Mild Interaction");
        int morningIdx = spoken.indexOf("8 o'clock");
        int noonIdx = spoken.indexOf("12 o'clock");

        assertTrue(scoreIdx >= 0);
        assertTrue(overdoseIdx > scoreIdx);
        assertTrue(highIdx > overdoseIdx);
        assertTrue(lowIdx > highIdx);
        assertTrue(morningIdx > lowIdx);
        assertTrue(noonIdx > morningIdx);
    }
}
