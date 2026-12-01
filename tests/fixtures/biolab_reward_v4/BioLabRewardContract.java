package org.localpilot.shared;

/**
 * Deterministic Phase-Aware Ecological Reward Contract (v7.3 / V4) for Microcosm BioLab PPO.
 *
 * Replaces myopic per-cell delta-energy (which penalizes DIVIDE at -0.7581) without introducing
 * reckless birth-spam bonuses (which caused -2.97% stress collapse in V2 ablation).
 * Strictly bounded in [-1, 1]; never modifies BioLabLpbt2Store or activates candidates.
 */
public final class BioLabRewardContract {
    public static final String REWARD_VERSION = "BIOLAB_REWARD_V4_PHASE_ECOLOGY";
    public static final int ACTION_EAT = 0;
    public static final int ACTION_SHELTER = 3;
    public static final float DEATH_REWARD = -1.0f;
    public static final float INCLUSIVE_ENERGY_SCALE = 2.0f;
    public static final float SAFE_DIVIDE_BONUS = 0.08f;
    public static final float HAZARD_DIVIDE_PENALTY = -0.15f;
    public static final float STRESS_SHELTER_BONUS = 0.06f;
    public static final float FORAGE_EAT_BONUS = 0.04f;
    public static final float SAFE_HAZARD_MAX = 0.25f;
    public static final float SAFE_FOOD_MIN = 0.25f;
    public static final float EAT_FOOD_MIN = 0.15f;
    public static final boolean AUTO_ACTIVATE_CANDIDATE = false;

    private BioLabRewardContract() {}

    public static float computeV4(boolean alive, int action, float energyBefore, float energyAfter,
                                  float childEnergyBorn, float localFood, float localHazard) {
        if (!alive) {
            return DEATH_REWARD;
        }
        if (!Float.isFinite(energyBefore) || !Float.isFinite(energyAfter)
                || !Float.isFinite(childEnergyBorn) || !Float.isFinite(localFood)
                || !Float.isFinite(localHazard)) {
            throw new IllegalArgumentException("Non-finite reward inputs");
        }
        float dEInclusive = (energyAfter + Math.max(0.0f, childEnergyBorn)) - energyBefore;
        float bonus = 0.0f;
        if (childEnergyBorn > 0.0f) {
            bonus = (localHazard <= SAFE_HAZARD_MAX && localFood >= SAFE_FOOD_MIN)
                    ? SAFE_DIVIDE_BONUS
                    : HAZARD_DIVIDE_PENALTY;
        } else if (action == ACTION_SHELTER && localHazard >= SAFE_HAZARD_MAX) {
            bonus = STRESS_SHELTER_BONUS;
        } else if (action == ACTION_EAT && localFood >= EAT_FOOD_MIN) {
            bonus = FORAGE_EAT_BONUS;
        }
        float raw = dEInclusive * INCLUSIVE_ENERGY_SCALE + bonus;
        return Math.max(-1.0f, Math.min(1.0f, raw));
    }
}
