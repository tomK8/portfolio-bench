package com.portfolio.domain.outlook;

import java.util.List;

/**
 * What one book's simulated outcomes add up to at the horizon, in pounds ({@link #nominal}) and in
 * today's money ({@link #real}, deflated by the inflation setting), plus the spread year by year.
 *
 * @param startGbp      today's value of the book
 * @param hurdleGbp     today's value grown at the hurdle rate to the horizon (nominal)
 * @param pBelowHurdle  share of scenarios ending below {@code hurdleGbp} — "worse than a gilt"
 * @param fan           P10 / median / P90 at the end of each year-step, nominal
 */
public record Outcome(double startGbp, double hurdleGbp, double pBelowHurdle, double deflator,
                      Stats nominal, Stats real, List<FanPoint> fan) {

    /**
     * @param median        half of outcomes end above it
     * @param mean          the average outcome
     * @param p10           worst 1-in-10
     * @param p90           best 1-in-10
     * @param pureGrowth    {@code exp(mean(ln W))}: the sure amount worth the same to someone for
     *                      whom a doubling and a halving cancel out. {@code null} when some
     *                      scenario ends at or below zero, where it is undefined — never 0.
     * @param moderateRisk  {@code 1 / mean(1 / W)}: the same for someone to whom a halving hurts
     *                      twice as much as a doubling helps. {@code null} on the same condition.
     */
    public record Stats(double median, double mean, double p10, double p90,
                        Double pureGrowth, Double moderateRisk) {

        Stats divide(double d) {
            return new Stats(median / d, mean / d, p10 / d, p90 / d,
                    pureGrowth == null ? null : pureGrowth / d,
                    moderateRisk == null ? null : moderateRisk / d);
        }
    }

    /** The spread after {@code years}, nominal; {@code deflator} turns it into today's money. */
    public record FanPoint(double years, double deflator, double p10, double median, double p90) {
    }
}
