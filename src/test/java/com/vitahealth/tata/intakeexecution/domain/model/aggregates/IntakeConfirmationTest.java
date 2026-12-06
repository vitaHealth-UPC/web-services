package com.vitahealth.tata.intakeexecution.domain.model.aggregates;

import static org.junit.jupiter.api.Assertions.*;

import com.vitahealth.tata.intakeexecution.domain.model.valueobjects.ConfirmationChannel;
import com.vitahealth.tata.intakeexecution.domain.model.valueobjects.IntakeStatus;
import com.vitahealth.tata.intakeexecution.domain.model.valueobjects.MedicationSnapshot;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class IntakeConfirmationTest {

  private static final Instant SCHEDULED_AT = Instant.parse("2026-10-06T13:00:00Z");
  private static final Instant LATE_AT = SCHEDULED_AT.plus(Intake.ON_TIME_GRACE).plusSeconds(60);

  @Test
  void confirmsPendingIntakeExactlyOnce() {
    var intake = pendingIntake();

    assertTrue(intake.confirm(SCHEDULED_AT, ConfirmationChannel.TOUCH));
    assertEquals(IntakeStatus.CONFIRMED, intake.status());

    assertFalse(intake.confirm(SCHEDULED_AT.plusSeconds(30), ConfirmationChannel.VOICE));
    assertEquals(IntakeStatus.CONFIRMED, intake.status());
    assertEquals(ConfirmationChannel.TOUCH, intake.confirmationChannel());
  }

  @Test
  void confirmationAfterTheGraceIsLate() {
    var intake = pendingIntake();

    assertTrue(intake.confirm(LATE_AT, ConfirmationChannel.VOICE));

    assertEquals(IntakeStatus.LATE, intake.status());
    assertEquals(LATE_AT, intake.confirmedAt());
    assertEquals(ConfirmationChannel.VOICE, intake.confirmationChannel());
  }

  @Test
  void confirmationShortlyBeforeOrAfterTheTimeIsOnTime() {
    var early = pendingIntake();
    assertTrue(
        early.confirm(SCHEDULED_AT.minus(Intake.CONFIRMABLE_BEFORE), ConfirmationChannel.TOUCH));
    assertEquals(IntakeStatus.CONFIRMED, early.status());

    var afterReminder = pendingIntake();
    assertTrue(
        afterReminder.confirm(SCHEDULED_AT.plus(Intake.ON_TIME_GRACE), ConfirmationChannel.TOUCH));
    assertEquals(IntakeStatus.CONFIRMED, afterReminder.status());
  }

  @Test
  void aDoseCannotBeTakenBeforeItsWindow() {
    var intake = pendingIntake();
    var tooEarly = SCHEDULED_AT.minus(Intake.CONFIRMABLE_BEFORE).minusSeconds(1);

    assertTrue(intake.isTooEarlyAt(tooEarly));
    assertThrows(
        IllegalStateException.class, () -> intake.confirm(tooEarly, ConfirmationChannel.TOUCH));
    assertEquals(IntakeStatus.PENDING, intake.status());
    assertNull(intake.confirmedAt());
  }

  @Test
  void retryOnLateIntakeIsIdempotent() {
    var intake = pendingIntake();
    intake.confirm(LATE_AT, ConfirmationChannel.TOUCH);

    assertFalse(intake.confirm(LATE_AT.plusSeconds(60), ConfirmationChannel.VOICE));
    assertEquals(IntakeStatus.LATE, intake.status());
    assertEquals(ConfirmationChannel.TOUCH, intake.confirmationChannel());
  }

  @Test
  void omittedIntakeCannotBeImplicitlyReplacedByConfirmation() {
    var intake =
        Intake.rehydrate(
            "intake-1",
            "treatment-1",
            "medication-1",
            "adult-1",
            new MedicationSnapshot("Losartán 50 mg", "1 comprimido", "Con agua"),
            SCHEDULED_AT,
            IntakeStatus.OMITTED,
            Instant.parse("2026-10-05T12:00:00Z"));

    assertThrows(
        IllegalStateException.class,
        () -> intake.confirm(SCHEDULED_AT.plusSeconds(3600), ConfirmationChannel.VOICE));
    assertEquals(IntakeStatus.OMITTED, intake.status());
  }

  @Test
  void delayedOmissionCannotReplaceAnyPersistedConfirmation() {
    var late = pendingIntake();
    late.confirm(LATE_AT, ConfirmationChannel.TOUCH);
    assertFalse(late.markOmitted());
    assertEquals(IntakeStatus.LATE, late.status());
    assertEquals(LATE_AT, late.confirmedAt());
    assertEquals(ConfirmationChannel.TOUCH, late.confirmationChannel());

    var onTime = pendingIntake();
    onTime.confirm(SCHEDULED_AT, ConfirmationChannel.TOUCH);
    assertFalse(onTime.markOmitted());
    assertEquals(IntakeStatus.CONFIRMED, onTime.status());
  }

  private static Intake pendingIntake() {
    return Intake.rehydrate(
        "intake-1",
        "treatment-1",
        "medication-1",
        "adult-1",
        new MedicationSnapshot("Losartán 50 mg", "1 comprimido", "Con agua"),
        SCHEDULED_AT,
        IntakeStatus.PENDING,
        Instant.parse("2026-10-05T12:00:00Z"));
  }
}
