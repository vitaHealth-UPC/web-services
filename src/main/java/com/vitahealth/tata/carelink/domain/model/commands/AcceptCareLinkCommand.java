package com.vitahealth.tata.carelink.domain.model.commands;

/**
 * Requests consumption of the caregiver-owned linking code without granting consent. The caregiver
 * is optional: the adult usually types only the code, which identifies the pending link by itself.
 */
public record AcceptCareLinkCommand(String caregiverId, String code) {
  /** Treats a blank caregiver as absent so the code alone resolves the relationship. */
  public AcceptCareLinkCommand {
    caregiverId = caregiverId == null || caregiverId.isBlank() ? null : caregiverId.strip();
  }

  /** Keeps the linking credential out of diagnostic output. */
  @Override
  public String toString() {
    return "AcceptCareLinkCommand[caregiverId=" + caregiverId + ", code=REDACTED]";
  }
}
