package com.arrheniq.scheduling;

/**
 * The kinds of inventory movement (URS-INV-001..006). {@code PLACE} adds units, the others take them out;
 * {@code REVERSAL} undoes exactly one earlier entry (URS-INV-005). {@code ADJUST} and {@code TRANSFER_TO_RESERVE}
 * are kept for migrated data and are not recorded by ArrheniQ itself.
 */
public enum InventoryEntryType { PLACE, PULL, EXTRA_PULL, DESTROY, REVERSAL, ADJUST, TRANSFER_TO_RESERVE }
