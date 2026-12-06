package com.vitahealth.tata.carelink;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import com.vitahealth.tata.carelink.application.CareLinkApplicationException;
import com.vitahealth.tata.carelink.application.internal.authorization.EnabledCaregiverAccountGuard;
import com.vitahealth.tata.carelink.application.internal.commandservices.AcceptCareLinkCommandHandler;
import com.vitahealth.tata.carelink.domain.model.aggregates.CareLink;
import com.vitahealth.tata.carelink.domain.model.commands.AcceptCareLinkCommand;
import com.vitahealth.tata.carelink.domain.model.valueobjects.LinkingCode;
import com.vitahealth.tata.carelink.domain.repositories.CareLinkRepository;
import com.vitahealth.tata.carelink.infrastructure.codegeneration.SecureLinkingCodeGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Verifies credential input bounds independently of HTTP validation. */
class LinkingEvidenceInputTest {
  @Test
  void overlongEvidenceCannotReachRepositoryLookup() {
    var links = mock(CareLinkRepository.class);
    var accounts = mock(EnabledCaregiverAccountGuard.class);
    var handler = new AcceptCareLinkCommandHandler(links, accounts, Clock.systemUTC());
    var failure =
        assertThrows(
            CareLinkApplicationException.class,
            () -> handler.handle(new AcceptCareLinkCommand("caregiver", "x".repeat(33))));
    assertThat(failure.code()).isEqualTo(CareLinkApplicationException.Code.INVALID_LINKING_CODE);
    verifyNoInteractions(links);
  }

  @Test
  void theCodeAloneAcceptsTheLinkForItsOwnCaregiver() {
    var now = Instant.parse("2026-10-14T12:00:00Z");
    var link =
        CareLink.createPending(
            "caregiver", "adult", LinkingCode.issue("R4WD-8KTN", now, Duration.ofMinutes(15)), now);
    var links = mock(CareLinkRepository.class);
    when(links.findByCodeForUpdate("R4WD-8KTN")).thenReturn(Optional.of(link));
    when(links.save(any())).thenAnswer(call -> call.getArgument(0));
    var accounts = mock(EnabledCaregiverAccountGuard.class);
    var handler =
        new AcceptCareLinkCommandHandler(
            links, accounts, Clock.fixed(now.plusSeconds(5), ZoneOffset.UTC));

    var accepted = handler.handle(new AcceptCareLinkCommand(" ", "r4wd-8ktn"));

    assertThat(accepted.caregiverId()).isEqualTo("caregiver");
    verify(accounts).requireEnabled("caregiver");
  }

  @Test
  void aCaregiverThatIsSentMustStillOwnTheCode() {
    var now = Instant.parse("2026-10-14T12:00:00Z");
    var link =
        CareLink.createPending(
            "caregiver", "adult", LinkingCode.issue("R4WD-8KTN", now, Duration.ofMinutes(15)), now);
    var links = mock(CareLinkRepository.class);
    when(links.findByCodeForUpdate("R4WD-8KTN")).thenReturn(Optional.of(link));
    var handler =
        new AcceptCareLinkCommandHandler(
            links, mock(EnabledCaregiverAccountGuard.class), Clock.systemUTC());

    var failure =
        assertThrows(
            CareLinkApplicationException.class,
            () -> handler.handle(new AcceptCareLinkCommand("someone-else", "R4WD-8KTN")));

    assertThat(failure.code()).isEqualTo(CareLinkApplicationException.Code.INVALID_LINKING_CODE);
    verify(links, never()).save(any());
  }

  @Test
  void legacyCodesRequireACaregiverEvenIfAllDigitsAreUnambiguous() {
    var links = mock(CareLinkRepository.class);
    var handler =
        new AcceptCareLinkCommandHandler(
            links, mock(EnabledCaregiverAccountGuard.class), Clock.systemUTC());

    var failure = assertThrows(
        CareLinkApplicationException.class,
        () -> handler.handle(new AcceptCareLinkCommand(null, "TATA-2345")));

    assertThat(failure.code()).isEqualTo(CareLinkApplicationException.Code.INVALID_LINKING_CODE);
    verifyNoInteractions(links);
  }

  @Test
  void generatedCodesAreEightUnambiguousCharacters() {
    var generator = new SecureLinkingCodeGenerator();
    for (int i = 0; i < 200; i++) {
      var code = generator.generate();
      assertThat(code).matches("[A-HJKMNP-Z2-9]{4}-[A-HJKMNP-Z2-9]{4}");
      assertThat(LinkingCode.supportsStandaloneAcceptance(code)).isTrue();
    }
  }

  @Test
  void issuedAndRestoredEvidenceRespectTheSameStorageBound() {
    var now = Instant.parse("2026-10-14T12:00:00Z");
    assertThat(LinkingCode.issue("x".repeat(32), now, Duration.ofMinutes(1)).value()).hasSize(32);
    assertThrows(
        IllegalArgumentException.class,
        () -> LinkingCode.issue("x".repeat(33), now, Duration.ofMinutes(1)));
    assertThrows(
        IllegalArgumentException.class,
        () -> LinkingCode.rehydrate("x".repeat(33), now.plusSeconds(60), null));
  }
}
