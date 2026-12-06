package com.vitahealth.tata.intakeexecution.application.internal.commandservices;

import static org.junit.jupiter.api.Assertions.*;

import com.vitahealth.tata.intakeexecution.application.IntakeApplicationException;
import com.vitahealth.tata.intakeexecution.domain.model.aggregates.Intake;
import com.vitahealth.tata.intakeexecution.domain.model.commands.ConfirmIntakeCommand;
import com.vitahealth.tata.intakeexecution.domain.model.valueobjects.ConfirmationChannel;
import com.vitahealth.tata.intakeexecution.domain.model.valueobjects.IntakeReportingCandidate;
import com.vitahealth.tata.intakeexecution.domain.model.valueobjects.IntakeStatus;
import com.vitahealth.tata.intakeexecution.domain.model.valueobjects.MedicationSnapshot;
import com.vitahealth.tata.intakeexecution.domain.repositories.IntakeRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ConfirmIntakeCommandHandlerTest {

  private static final Instant SCHEDULED_AT = Instant.parse("2026-10-06T13:00:00Z");
  private static final Clock ON_TIME_CLOCK = Clock.fixed(SCHEDULED_AT, ZoneOffset.UTC);

  @Test
  void offlineActionUsesOriginalTimeAndReplayPublishesOnce() {
    var repository = new SingleIntakeRepository(pendingIntake());
    var events = new java.util.ArrayList<Object>();
    var handler =
        new ConfirmIntakeCommandHandler(
            repository,
            events::add,
            Clock.fixed(SCHEDULED_AT.plusSeconds(7200), ZoneOffset.UTC),
            id -> true);
    var command = new ConfirmIntakeCommand("intake-1", ConfirmationChannel.TOUCH, SCHEDULED_AT);
    var result = handler.handle(command);
    assertEquals(IntakeStatus.CONFIRMED, result.status());
    assertEquals(SCHEDULED_AT, result.confirmedAt());
    assertTrue(handler.handle(command).alreadyConfirmed());
    assertEquals(1, events.size());
    assertEquals(1, repository.saveCalls);
  }

  @Test
  void rejectsFuturePreCreationAndVoiceDeviceTimesWithoutSaving() {
    var repository = new SingleIntakeRepository(pendingIntake());
    var handler =
        new ConfirmIntakeCommandHandler(repository, event -> fail(), ON_TIME_CLOCK, id -> true);
    for (var command :
        List.of(
            new ConfirmIntakeCommand(
                "intake-1", ConfirmationChannel.TOUCH, SCHEDULED_AT.plusSeconds(1)),
            new ConfirmIntakeCommand("intake-1", ConfirmationChannel.TOUCH, Instant.EPOCH),
            new ConfirmIntakeCommand("intake-1", ConfirmationChannel.VOICE, SCHEDULED_AT))) {
      var failure = assertThrows(IntakeApplicationException.class, () -> handler.handle(command));
      assertEquals(IntakeApplicationException.Code.VALIDATION_ERROR, failure.code());
    }
    assertEquals(0, repository.saveCalls);
  }

  @Test
  void rejectsADoseConfirmedBeforeItsWindowWithoutSaving() {
    var repository = new SingleIntakeRepository(pendingIntake());
    var tooEarly = SCHEDULED_AT.minus(Intake.CONFIRMABLE_BEFORE).minusSeconds(1);
    var handler =
        new ConfirmIntakeCommandHandler(
            repository, event -> fail(), Clock.fixed(tooEarly, ZoneOffset.UTC), id -> true);

    var failure =
        assertThrows(
            IntakeApplicationException.class,
            () -> handler.handle(new ConfirmIntakeCommand("intake-1", ConfirmationChannel.TOUCH)));

    assertEquals(IntakeApplicationException.Code.INTAKE_TOO_EARLY, failure.code());
    assertEquals(0, repository.saveCalls);
  }

  @Test
  void confirmsPendingIntakeAndPersistsTransition() {
    var repository = new SingleIntakeRepository(pendingIntake());
    var handler =
        new ConfirmIntakeCommandHandler(
            repository, event -> {}, ON_TIME_CLOCK, olderAdultId -> true);

    var result = handler.handle(new ConfirmIntakeCommand(" intake-1 ", ConfirmationChannel.TOUCH));

    assertEquals(IntakeStatus.CONFIRMED, result.status());
    assertEquals(1, repository.saveCalls);
    assertFalse(result.alreadyConfirmed());
  }

  @Test
  void retryFromAnotherChannelDoesNotCreateAnotherTransition() {
    var repository = new SingleIntakeRepository(pendingIntake());
    var events = new java.util.ArrayList<Object>();
    var handler =
        new ConfirmIntakeCommandHandler(
            repository, events::add, ON_TIME_CLOCK, olderAdultId -> true);

    handler.handle(new ConfirmIntakeCommand("intake-1", ConfirmationChannel.TOUCH));
    var retry = handler.handle(new ConfirmIntakeCommand("intake-1", ConfirmationChannel.VOICE));

    assertEquals(IntakeStatus.CONFIRMED, retry.status());
    assertTrue(retry.alreadyConfirmed());
    assertEquals(1, repository.saveCalls);
    assertEquals(1, events.size());
    var event =
        (com.vitahealth.tata.intakeexecution.domain.model.events.IntakeConfirmed) events.getFirst();
    assertEquals("medication-1", event.medicationId());
    assertEquals("adult-1", event.olderAdultId());
    assertEquals(repository.intake.confirmedAt(), event.confirmedAt());
    assertEquals(ConfirmationChannel.TOUCH, repository.intake.confirmationChannel());
  }

  @Test
  void classifiesConfirmationAfterTheGraceAsLate() {
    var repository = new SingleIntakeRepository(pendingIntake());
    var lateAt = SCHEDULED_AT.plus(Intake.ON_TIME_GRACE).plusSeconds(60);
    var lateClock = Clock.fixed(lateAt, ZoneOffset.UTC);
    var handler =
        new ConfirmIntakeCommandHandler(repository, event -> {}, lateClock, olderAdultId -> true);

    var result = handler.handle(new ConfirmIntakeCommand("intake-1", ConfirmationChannel.TOUCH));

    assertEquals(IntakeStatus.LATE, result.status());
    assertEquals(lateAt, result.confirmedAt());
  }

  @Test
  void returnsNotFoundWhenIntakeDoesNotExist() {
    var handler =
        new ConfirmIntakeCommandHandler(
            new SingleIntakeRepository(null), event -> {}, ON_TIME_CLOCK, olderAdultId -> true);

    var exception =
        assertThrows(
            IntakeApplicationException.class,
            () -> handler.handle(new ConfirmIntakeCommand("missing", ConfirmationChannel.TOUCH)));

    assertEquals(IntakeApplicationException.Code.INTAKE_NOT_FOUND, exception.code());
  }

  @Test
  void rejectsConfirmationAfterOmission() {
    var repository =
        new SingleIntakeRepository(
            Intake.rehydrate(
                "intake-1",
                "treatment-1",
                "medication-1",
                "adult-1",
                new MedicationSnapshot("Losartán 50 mg", "1 comprimido", "Con agua"),
                SCHEDULED_AT,
                IntakeStatus.OMITTED,
                Instant.parse("2026-10-05T12:00:00Z")));
    var handler =
        new ConfirmIntakeCommandHandler(
            repository, event -> {}, ON_TIME_CLOCK, olderAdultId -> true);

    var exception =
        assertThrows(
            IntakeApplicationException.class,
            () -> handler.handle(new ConfirmIntakeCommand("intake-1", ConfirmationChannel.VOICE)));

    assertEquals(IntakeApplicationException.Code.INTAKE_NOT_CONFIRMABLE, exception.code());
    assertEquals(0, repository.saveCalls);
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

  private static final class SingleIntakeRepository implements IntakeRepository {
    /** Single-threaded fixture; persistence tests verify row locking. */
    @Override
    public Optional<Intake> findByIdForConfirmation(String id) {
      return findById(id);
    }

    @Override
    public List<IntakeReportingCandidate> findUnreportedPendingDueAfter(
        Instant cutoff, IntakeReportingCandidate after, int limit) {
      throw new UnsupportedOperationException("omission reporting is outside this fixture");
    }

    @Override
    public List<String> findOlderAdultIdsWithIntakes(
        Instant from, Instant to, String after, int limit) {
      throw new UnsupportedOperationException("participant discovery is outside this fixture");
    }

    /** Single-threaded fixture; database serialization is verified by integration tests. */
    @Override
    public List<Intake> findFutureByTreatmentIdForUpdate(String treatmentId, Instant from) {
      throw new UnsupportedOperationException(
          "schedule reconciliation is outside this test fixture");
    }

    public java.util.List<Intake> findAgenda(
        String olderAdultId, java.time.Instant from, java.time.Instant to) {
      throw new UnsupportedOperationException();
    }

    private Intake intake;
    private int saveCalls;

    private SingleIntakeRepository(Intake intake) {
      this.intake = intake;
    }

    @Override
    public List<Intake> saveAll(List<Intake> intakes) {
      saveCalls++;
      if (!intakes.isEmpty()) {
        intake = intakes.getFirst();
      }
      return intakes;
    }

    @Override
    public Optional<Intake> findById(String id) {
      return intake != null && intake.id().equals(id) ? Optional.of(intake) : Optional.empty();
    }

    @Override
    public List<Intake> findFutureByTreatmentId(String treatmentId, Instant from) {
      return List.of();
    }

    @Override
    public void deleteAll(List<Intake> intakes) {}

    @Override
    public Optional<Intake> findNextPendingByOlderAdultId(String olderAdultId, Instant from) {
      return Optional.empty();
    }
  }
}
