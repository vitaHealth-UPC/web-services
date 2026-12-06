package com.vitahealth.tata.carelink.interfaces.rest.resources;

import com.vitahealth.tata.carelink.domain.model.valueobjects.LinkingCode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Supplied linking evidence for the public acceptance operation. The code alone is enough;
 * caregiverId stays accepted for clients that still send it and is then checked.
 */
public record AcceptCareLinkResource(
    String caregiverId, @NotBlank @Size(max = LinkingCode.MAX_LENGTH) String code) {
  /** Omits personal data and credentials from diagnostic output. */
  @Override
  public String toString() {
    return "AcceptCareLinkResource[code=REDACTED]";
  }
}
