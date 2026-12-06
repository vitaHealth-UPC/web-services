package com.vitahealth.tata.intakeexecution;

import static org.junit.jupiter.api.Assertions.*;

import com.vitahealth.tata.intakeexecution.application.internal.commandservices.ConfirmIntakeCommandHandler;
import com.vitahealth.tata.intakeexecution.domain.model.aggregates.Intake;
import com.vitahealth.tata.intakeexecution.domain.model.commands.ConfirmIntakeCommand;
import com.vitahealth.tata.intakeexecution.domain.model.events.IntakeConfirmed;
import com.vitahealth.tata.intakeexecution.domain.model.events.IntakeUnconfirmed;
import com.vitahealth.tata.intakeexecution.domain.model.valueobjects.ConfirmationChannel;
import com.vitahealth.tata.intakeexecution.domain.model.valueobjects.MedicationSnapshot;
import com.vitahealth.tata.intakeexecution.domain.repositories.IntakeRepository;
import com.vitahealth.tata.omissionescalation.domain.model.valueobjects.OmissionCaseStatus;
import com.vitahealth.tata.omissionescalation.domain.repositories.IOmissionCaseRepository;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:confirmation;DB_CLOSE_DELAY=-1",
      "tata.omission.grace-period=PT30M"
    })
@ActiveProfiles("test")
class IntakeConfirmationIntegrationTest {
  @Autowired IntakeRepository intakes;
  @Autowired IOmissionCaseRepository cases;
  @Autowired ConfirmIntakeCommandHandler handler;
  @Autowired ApplicationEventPublisher publisher;
  @Autowired EventRecorder recorder;

  @Autowired
  com.vitahealth.tata.intakeexecution.application.internal.commandservices
          .MarkIntakeOmittedCommandHandler
      omissionHandler;

  @TestConfiguration
  static class Configuration {
    @Bean
    EventRecorder eventRecorder() {
      return new EventRecorder();
    }
  }

  static class EventRecorder {
    final List<IntakeConfirmed> events = new CopyOnWriteArrayList<>();

    @EventListener
    public void confirmed(IntakeConfirmed event) {
      events.add(event);
    }
  }

  private Intake pending() {
    return pending(Instant.now());
  }

  private Intake pending(Instant scheduledAt) {
    var intake =
        Intake.createScheduled(
            java.util.UUID.randomUUID().toString(),
            java.util.UUID.randomUUID().toString(),
            java.util.UUID.randomUUID().toString(),
            new MedicationSnapshot("Losartan", "1 tablet", "With water"),
            scheduledAt,
            scheduledAt);
    return intakes.saveAll(List.of(intake)).getFirst();
  }

  @Test
  void confirmationResolvesUuidOmissionAndPersistsOriginalMetadata() {
    var intake = pending();
    publisher.publishEvent(
        new IntakeUnconfirmed(
            intake.id(), intake.olderAdultId(), "Losartan", intake.scheduledAt()));
    var initial = handler.handle(new ConfirmIntakeCommand(intake.id(), ConfirmationChannel.TOUCH));
    assertFalse(initial.alreadyConfirmed());
    var saved = intakes.findById(intake.id()).orElseThrow();
    assertNotNull(saved.confirmedAt());
    assertEquals(ConfirmationChannel.TOUCH, saved.confirmationChannel());
    assertEquals(
        OmissionCaseStatus.RESOLVED, cases.findByIntakeId(intake.id()).orElseThrow().getStatus());
    var replay = handler.handle(new ConfirmIntakeCommand(intake.id(), ConfirmationChannel.VOICE));
    assertTrue(replay.alreadyConfirmed());
    var retried = intakes.findById(intake.id()).orElseThrow();
    assertEquals(saved.confirmedAt(), retried.confirmedAt());
    assertEquals(ConfirmationChannel.TOUCH, retried.confirmationChannel());
    assertEquals(1, recorder.events.stream().filter(e -> e.intakeId().equals(intake.id())).count());
  }

  @Test
  void delayedOmissionKeepsTheLateConfirmationAndItsOriginalMetadata() {
    var intake = pending(Instant.now().minus(Intake.ON_TIME_GRACE).minusSeconds(60));
    var initial = handler.handle(new ConfirmIntakeCommand(intake.id(), ConfirmationChannel.TOUCH));
    assertEquals(
        com.vitahealth.tata.intakeexecution.domain.model.valueobjects.IntakeStatus.LATE,
        initial.status());
    omissionHandler.handle(
        new com.vitahealth.tata.intakeexecution.domain.model.commands.MarkIntakeOmittedCommand(
            intake.id()));
    var persisted = intakes.findById(intake.id()).orElseThrow();
    assertEquals(initial.status(), persisted.status());
    assertEquals(initial.confirmedAt(), persisted.confirmedAt());
    assertEquals(ConfirmationChannel.TOUCH, persisted.confirmationChannel());
    assertTrue(
        handler
            .handle(new ConfirmIntakeCommand(intake.id(), ConfirmationChannel.VOICE))
            .alreadyConfirmed());
  }

  @Autowired
  com.vitahealth.tata.omissionescalation.application.internal.commandservices
          .EvaluateGracePeriodCommandHandler
      evaluation;

  @Test
  void offlineConfirmationReconcilesOmissionAndClosesHistoricalCaseOnce() {
    var scheduled =
        Instant.now().minusSeconds(7200).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    var intake =
        intakes
            .saveAll(
                List.of(
                    Intake.createScheduled(
                        java.util.UUID.randomUUID().toString(),
                        java.util.UUID.randomUUID().toString(),
                        java.util.UUID.randomUUID().toString(),
                        new MedicationSnapshot("Losartan", "1 tablet", "With water"),
                        scheduled,
                        scheduled.minusSeconds(60))))
            .getFirst();
    publisher.publishEvent(
        new IntakeUnconfirmed(intake.id(), intake.olderAdultId(), "Losartan", scheduled));
    evaluation.handle(
        new com.vitahealth.tata.omissionescalation.domain.model.commands.EvaluateGracePeriodCommand(
            Instant.now()));
    var original = cases.findByIntakeId(intake.id()).orElseThrow();
    assertNotNull(original.getOmittedAt());
    assertEquals(
        com.vitahealth.tata.intakeexecution.domain.model.valueobjects.IntakeStatus.OMITTED,
        intakes.findById(intake.id()).orElseThrow().status());
    var command = new ConfirmIntakeCommand(intake.id(), ConfirmationChannel.TOUCH, scheduled);
    var result = handler.handle(command);
    assertEquals(
        com.vitahealth.tata.intakeexecution.domain.model.valueobjects.IntakeStatus.CONFIRMED,
        result.status());
    assertEquals(scheduled, result.confirmedAt());
    var closed = cases.findByIntakeId(intake.id()).orElseThrow();
    assertEquals(OmissionCaseStatus.CLOSED, closed.getStatus());
    assertEquals(original.getOmittedAt(), closed.getOmittedAt());
    assertEquals(original.getAlerts().size(), closed.getAlerts().size());
    assertTrue(handler.handle(command).alreadyConfirmed());
    assertEquals(1, recorder.events.stream().filter(e -> e.intakeId().equals(intake.id())).count());
  }

  @Test
  void concurrentTouchAndVoicePublishOneConfirmation() throws Exception {
    var intake = pending();
    var start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var touch =
          executor.submit(
              () -> {
                start.await();
                return handler.handle(
                    new ConfirmIntakeCommand(intake.id(), ConfirmationChannel.TOUCH));
              });
      var voice =
          executor.submit(
              () -> {
                start.await();
                return handler.handle(
                    new ConfirmIntakeCommand(intake.id(), ConfirmationChannel.VOICE));
              });
      start.countDown();
      var touchResult = touch.get(20, TimeUnit.SECONDS);
      var voiceResult = voice.get(20, TimeUnit.SECONDS);
      assertNotEquals(touchResult.alreadyConfirmed(), voiceResult.alreadyConfirmed());
      assertEquals(touchResult.confirmedAt(), voiceResult.confirmedAt());
    }
    assertEquals(1, recorder.events.stream().filter(e -> e.intakeId().equals(intake.id())).count());
  }
}
