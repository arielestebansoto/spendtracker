package com.arielsoto.spendtracker.spend;

/**
 * Reclassify needs a Spend whose data came from Enrichment. A FAILED Spend has none (it must be retried
 * instead), and neither does a FAILED Spend the user completed by hand.
 */
public class SpendNotReclassifiableException extends RuntimeException {
    public SpendNotReclassifiableException() {
        super("Only a spend read from its receipt can be reclassified");
    }
}
