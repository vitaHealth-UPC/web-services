package com.vitahealth.tata.carelink.infrastructure.codegeneration;

import com.vitahealth.tata.carelink.application.internal.outboundservices.LinkingCodeGenerator;
import com.vitahealth.tata.carelink.domain.model.valueobjects.LinkingCode;
import java.security.SecureRandom;
import org.springframework.stereotype.Component;

/**
 * Eight random characters from an alphabet without look-alike symbols (no 0/O, 1/I/L), shown as
 * two groups: about 10^12 combinations, so the code alone is enough for the adult to type.
 */
@Component
public class SecureLinkingCodeGenerator implements LinkingCodeGenerator {
  private static final char[] ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789".toCharArray();
  private final SecureRandom random = new SecureRandom();

  /** Produces one candidate such as {@code R4WD-8KTN}; issuance owns collision handling. */
  @Override
  public String generate() {
    String candidate;
    do {
      candidate = generateCandidate();
    } while (!LinkingCode.supportsStandaloneAcceptance(candidate));
    return candidate;
  }

  private String generateCandidate() {
    var value = new StringBuilder(9);
    for (int i = 0; i < 8; i++) {
      if (i == 4) value.append('-');
      value.append(ALPHABET[random.nextInt(ALPHABET.length)]);
    }
    return value.toString();
  }
}
