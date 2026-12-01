package org.localpilot.shared;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Hardened PPO training intake contract for FROZEN collective/role adapter snapshots (v7.1.4).
 *
 * Zero neural-engine duplication & exact float32 JS <-> Java parity:
 * 1. Uses the single shared org.localpilot.shared.StudentPolicyNet (fromBytes / forward / h2 / value)
 *    with exact float32 raw actor logit accumulation matching BioLabNativePolicy and microcosm.html
 *    (eliminates FLOAT32_ACCUMULATION_MISMATCH and removes duplicate LPS2 evaluator).
 * 2. Exact v7 Walsh/tanh 4D projection projectHidden4(h2) = tanh(v / 8.0).
 * 3. Exact JS rank-major adapter indexing w[r * 6 + a] (r in 0..3, a in 0..5).
 * 4. Recomputes adapterDelta[6], masked softmax probs[6], oldLogProb, and criticValue for EVERY
 *    record and rejects any mismatch fail-closed.
 * 5. Preserves AUTO_ACTIVATE_CANDIDATE = false; BioLabLpbt2Store.java is unchanged.
 */
public final class BioLabFrozenAdapterPpoContract {
    public static final boolean AUTO_ACTIVATE_CANDIDATE = false;
    public static final int MIN_PPO_TRANSITIONS = 128;
    public static final int ADAPTER_RANK = 4;
    public static final int ADAPTER_DIM = ADAPTER_RANK * BioLabLpbt2Store.ACTIONS; // 24
    public static final int FULL_ACTION_MASK = 63; // 0b111111
    public static final float WEIGHT_LIMIT = 2.0f;
    public static final float DELTA_VERIFY_TOL = 1e-5f;
    public static final float PROB_VERIFY_TOL = 1e-5f;
    public static final float CRITIC_VERIFY_TOL = 1e-5f;

    /**
     * Result of evaluating the shared StudentPolicyNet on a 6-feature BioLab observation.
     */
    public static final class NativeEval {
        public final float[] rawLogits6;
        public final float[] proj4;
        public final float criticValue;

        NativeEval(float[] rawLogits6, float[] proj4, float criticValue) {
            this.rawLogits6 = rawLogits6;
            this.proj4 = proj4;
            this.criticValue = criticValue;
        }
    }

    /**
     * Runs the shared StudentPolicyNet (exact float32 accumulation, matching JS dot32 & BioLabNativePolicy)
     * and computes raw actor logits, Walsh/tanh 4D projection, and criticValue.
     */
    public static NativeEval evaluateSharedPolicy(StudentPolicyNet model, float[] obs6) {
        if (model == null || model.actionCount != BioLabLpbt2Store.ACTIONS) {
            throw new IllegalArgumentException("Expected 6-action shared StudentPolicyNet");
        }
        if (obs6 == null || obs6.length != BioLabLpbt2Store.OBS_DIM) {
            throw new IllegalArgumentException("Expected 6 BioLab observation features");
        }
        float[] obs64 = new float[StudentPolicyNet.INPUT];
        System.arraycopy(obs6, 0, obs64, 0, BioLabLpbt2Store.OBS_DIM);
        StudentPolicyNet.Forward fwd = model.forward(obs64, FULL_ACTION_MASK);
        float[] h2 = fwd.h2();
        float[] rawLogits = new float[BioLabLpbt2Store.ACTIONS];
        for (int a = 0; a < BioLabLpbt2Store.ACTIONS; a++) {
            float sum = model.ba[a];
            int base = a * StudentPolicyNet.HIDDEN;
            for (int j = 0; j < StudentPolicyNet.HIDDEN; j++) {
                sum += model.wa[base + j] * h2[j];
            }
            if (!Float.isFinite(sum)) {
                throw new IllegalStateException("Non-finite raw actor logit at action " + a);
            }
            rawLogits[a] = sum;
        }
        float[] proj4 = projectHidden4(h2);
        return new NativeEval(rawLogits, proj4, fwd.value());
    }

    /**
     * Exact v7 Walsh/tanh 4D projection from microcosm.html:
     * for r in 0..3: v = sum_{j=0..63} (((j >> r) & 1) ? -1 : 1) * h2[j]; out[r] = tanh(v / 8).
     */
    public static float[] projectHidden4(float[] h2) {
        if (h2 == null || h2.length != StudentPolicyNet.HIDDEN) {
            throw new IllegalArgumentException("Expected 64-element h2 hidden layer");
        }
        float[] out = new float[ADAPTER_RANK];
        for (int r = 0; r < ADAPTER_RANK; r++) {
            double v = 0.0;
            for (int j = 0; j < StudentPolicyNet.HIDDEN; j++) {
                v += (((j >> r) & 1) != 0 ? -1.0 : 1.0) * (double) h2[j];
            }
            out[r] = (float) Math.tanh(v / 8.0);
        }
        return out;
    }

    /**
     * Immutable, canonically-hashed snapshot of frozen adapter weights in JS rank-major layout:
     * weight index = r * 6 + a (r in 0..3, a in 0..5).
     */
    public static final class FrozenAdapterSnapshot {
        public static final int SNAPSHOT_MAGIC = 0x4c504653; // "LPFS"
        private final Map<String, float[]> weightsByKey;
        private final byte[] canonicalBytes;
        private final byte[] sha256;

        public FrozenAdapterSnapshot(Map<String, float[]> rawWeightsByKey) {
            if (rawWeightsByKey == null) {
                throw new IllegalArgumentException("rawWeightsByKey required");
            }
            TreeMap<String, float[]> sorted = new TreeMap<>();
            for (Map.Entry<String, float[]> e : rawWeightsByKey.entrySet()) {
                String k = e.getKey();
                float[] w = e.getValue();
                if (k == null || k.isEmpty() || w == null || w.length != ADAPTER_DIM) {
                    throw new IllegalArgumentException("Invalid adapter snapshot entry: " + k);
                }
                float[] copy = new float[ADAPTER_DIM];
                for (int i = 0; i < ADAPTER_DIM; i++) {
                    if (!Float.isFinite(w[i]) || Math.abs(w[i]) > WEIGHT_LIMIT) {
                        throw new IllegalArgumentException("Out-of-range/non-finite weight in " + k);
                    }
                    copy[i] = w[i];
                }
                sorted.put(k, copy);
            }
            this.weightsByKey = Collections.unmodifiableMap(sorted);
            this.canonicalBytes = encodeCanonical(sorted);
            this.sha256 = BioLabLpbt2Store.sha256(this.canonicalBytes);
        }

        public static String scopeKey(int adapterModeCode, int lineageId, int colonyId, int roleId) {
            boolean isColony = (adapterModeCode == 3 && colonyId > 0);
            int kind = isColony ? 1 : 0;
            int id = isColony ? colonyId : lineageId;
            int role = isColony ? roleId : 0;
            return kind + ":" + id + ":" + role;
        }

        public byte[] canonicalBytes() { return canonicalBytes.clone(); }
        public byte[] sha256() { return sha256.clone(); }
        public int entryCount() { return weightsByKey.size(); }

        /**
         * Exact JS rank-major adapter delta: delta[a] = sum_{r=0..3} w[r * 6 + a] * proj4[r].
         */
        public float[] computeExpectedDelta6(int adapterModeCode, int lineageId, int colonyId,
                                             int roleId, float[] proj4) {
            float[] out = new float[BioLabLpbt2Store.ACTIONS];
            if (adapterModeCode == 0 || adapterModeCode == 2) {
                return out;
            }
            if (proj4 == null || proj4.length != ADAPTER_RANK) {
                throw new IllegalArgumentException("proj4 must have length 4");
            }
            String key = scopeKey(adapterModeCode, lineageId, colonyId, roleId);
            float[] w = weightsByKey.get(key);
            if (w == null) {
                return out;
            }
            for (int a = 0; a < BioLabLpbt2Store.ACTIONS; a++) {
                double s = 0.0;
                for (int r = 0; r < ADAPTER_RANK; r++) {
                    s += (double) w[r * BioLabLpbt2Store.ACTIONS + a] * (double) proj4[r];
                }
                out[a] = (float) s;
            }
            return out;
        }

        private static byte[] encodeCanonical(TreeMap<String, float[]> sorted) {
            try {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                try (DataOutputStream out = new DataOutputStream(baos)) {
                    out.writeInt(SNAPSHOT_MAGIC);
                    out.writeInt(sorted.size());
                    for (Map.Entry<String, float[]> e : sorted.entrySet()) {
                        out.writeUTF(e.getKey());
                        for (float v : e.getValue()) {
                            out.writeFloat(v);
                        }
                    }
                }
                return baos.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException("Canonical encoding failed", e);
            }
        }
    }

    public static final class FrozenSnapshotManifest {
        public final StudentPolicyNet basePolicy;
        public final FrozenAdapterSnapshot frozenSnapshot;
        private final byte[] basePolicySha256;
        private final byte[] frozenAdapterStateSha256;
        public final int expectedAdapterModeCode;
        public final boolean adaptersFrozen;

        public FrozenSnapshotManifest(StudentPolicyNet basePolicy,
                                      FrozenAdapterSnapshot frozenSnapshot,
                                      int expectedAdapterModeCode,
                                      boolean adaptersFrozen) {
            if (basePolicy == null || basePolicy.actionCount != BioLabLpbt2Store.ACTIONS) {
                throw new IllegalArgumentException("Valid 6-action StudentPolicyNet is required");
            }
            if (frozenSnapshot == null) {
                throw new IllegalArgumentException("Actual FrozenAdapterSnapshot is required");
            }
            if (!adaptersFrozen) {
                throw new IllegalArgumentException("PPO contract requires adaptersFrozen=true");
            }
            if (expectedAdapterModeCode < 0 || expectedAdapterModeCode > 3) {
                throw new IllegalArgumentException("Invalid expectedAdapterModeCode");
            }
            this.basePolicy = basePolicy;
            this.frozenSnapshot = frozenSnapshot;
            try {
                this.basePolicySha256 = BioLabLpbt2Store.sha256(basePolicy.toBytes());
            } catch (IOException invalid) {
                throw new IllegalArgumentException("Invalid base policy", invalid);
            }
            this.frozenAdapterStateSha256 = frozenSnapshot.sha256();
            this.expectedAdapterModeCode = expectedAdapterModeCode;
            this.adaptersFrozen = true;
        }

        public static FrozenSnapshotManifest fromPolicyBytes(byte[] lps2Bytes,
                                                             FrozenAdapterSnapshot frozenSnapshot,
                                                             int expectedAdapterModeCode,
                                                             boolean adaptersFrozen) {
            try {
                return new FrozenSnapshotManifest(StudentPolicyNet.fromBytes(lps2Bytes), frozenSnapshot, expectedAdapterModeCode, adaptersFrozen);
            } catch (IOException invalid) {
                throw new IllegalArgumentException("Invalid LPS2", invalid);
            }
        }

        public byte[] basePolicySha256() { return basePolicySha256.clone(); }
        public byte[] frozenAdapterStateSha256() { return frozenAdapterStateSha256.clone(); }
    }

    public static final class IntakeVerdict {
        public final boolean accepted;
        public final String reason;
        public final int acceptedChunks;
        public final int acceptedTransitions;
        public final int terminalTransitions;
        public final double maxProbError;
        public final double maxLogpError;
        public final double maxAdapterDeltaError;
        public final double maxCriticError;
        public final boolean autoActivateCandidate;

        private IntakeVerdict(boolean accepted, String reason, int acceptedChunks,
                              int acceptedTransitions, int terminalTransitions,
                              double maxProbError, double maxLogpError,
                              double maxAdapterDeltaError, double maxCriticError) {
            this.accepted = accepted;
            this.reason = reason;
            this.acceptedChunks = acceptedChunks;
            this.acceptedTransitions = acceptedTransitions;
            this.terminalTransitions = terminalTransitions;
            this.maxProbError = maxProbError;
            this.maxLogpError = maxLogpError;
            this.maxAdapterDeltaError = maxAdapterDeltaError;
            this.maxCriticError = maxCriticError;
            this.autoActivateCandidate = AUTO_ACTIVATE_CANDIDATE;
        }

        public static IntakeVerdict ok(int chunks, int transitions, int terminals,
                                       double maxProbErr, double maxLogpErr,
                                       double maxDeltaErr, double maxCriticErr) {
            return new IntakeVerdict(true, "READY_FOR_OFFLINE_PPO_CANDIDATE",
                    chunks, transitions, terminals, maxProbErr, maxLogpErr, maxDeltaErr, maxCriticErr);
        }

        public static IntakeVerdict reject(String reason) {
            return new IntakeVerdict(false, reason, 0, 0, 0, 0.0, 0.0, 0.0, 0.0);
        }
    }

    private BioLabFrozenAdapterPpoContract() {}

    /**
     * Computes exact masked softmax probabilities matching microcosm.html chooseAction().
     */
    public static float[] computeMaskedSoftmax(float[] rawLogits6, float[] heritableBias6,
                                               float[] adapterDelta6, int actionMask) {
        double[] scores = new double[BioLabLpbt2Store.ACTIONS];
        double peak = Double.NEGATIVE_INFINITY;
        for (int a = 0; a < BioLabLpbt2Store.ACTIONS; a++) {
            if ((actionMask & (1 << a)) != 0) {
                double s = (double) rawLogits6[a] + (double) heritableBias6[a] + (double) adapterDelta6[a];
                scores[a] = s;
                if (s > peak) peak = s;
            } else {
                scores[a] = Double.NEGATIVE_INFINITY;
            }
        }
        double sum = 0.0;
        double[] exps = new double[BioLabLpbt2Store.ACTIONS];
        for (int a = 0; a < BioLabLpbt2Store.ACTIONS; a++) {
            if (scores[a] > Double.NEGATIVE_INFINITY) {
                exps[a] = Math.exp(scores[a] - peak);
                sum += exps[a];
            }
        }
        float[] probs = new float[BioLabLpbt2Store.ACTIONS];
        double inv = sum > 0.0 ? (1.0 / sum) : 0.0;
        for (int a = 0; a < BioLabLpbt2Store.ACTIONS; a++) {
            probs[a] = (float) (exps[a] * inv);
        }
        return probs;
    }

    /**
     * Validates LPBT2 chunks against the single shared StudentPolicyNet + FrozenAdapterSnapshot
     * (exact float32 accumulation, Walsh/tanh projection, w[r*6+a] layout, masked softmax, criticValue).
     */
    public static IntakeVerdict validateBatchForPpo(List<BioLabLpbt2Store.Chunk> chunks,
                                                    FrozenSnapshotManifest manifest,
                                                    List<BioLabLpbt2Store.Record> outEligibleRecords) {
        if (chunks == null || chunks.isEmpty() || manifest == null
                || manifest.basePolicy == null || manifest.frozenSnapshot == null) {
            return IntakeVerdict.reject("Empty chunks or missing basePolicy/frozenSnapshot");
        }
        byte[] recomputedSnapSha = BioLabLpbt2Store.sha256(manifest.frozenSnapshot.canonicalBytes());
        byte[] expAdapter = manifest.frozenAdapterStateSha256();
        if (!BioLabLpbt2Store.shaEquals(recomputedSnapSha, expAdapter)) {
            return IntakeVerdict.reject("Frozen adapter snapshot SHA-256 self-check failed");
        }
        byte[] expPolicy = manifest.basePolicySha256();

        int acceptedChunks = 0;
        int totalRecs = 0;
        int terminals = 0;
        double maxProbErr = 0.0;
        double maxLogpErr = 0.0;
        double maxDeltaErr = 0.0;
        double maxCriticErr = 0.0;
        List<BioLabLpbt2Store.Record> staged = new ArrayList<>();

        for (BioLabLpbt2Store.Chunk c : chunks) {
            if (c == null || !c.isAdaptersFrozen() || !c.isPpoEligible()) {
                return IntakeVerdict.reject("Unfrozen or diagnostic-only LPBT2 chunk rejected for PPO");
            }
            if (!BioLabLpbt2Store.shaEquals(c.policySha256(), expPolicy)) {
                return IntakeVerdict.reject("basePolicySha256 mismatch with shared StudentPolicyNet");
            }
            if (!BioLabLpbt2Store.shaEquals(c.adapterStateSha256(), expAdapter)) {
                return IntakeVerdict.reject("adapterStateSha256 mismatch with FrozenAdapterSnapshot");
            }
            for (BioLabLpbt2Store.Record r : c.records()) {
                if (r == null) return IntakeVerdict.reject("Null record in chunk");
                if (!r.frozenSnapshot) return IntakeVerdict.reject("Record lacks frozenSnapshot=true bit");
                if (r.adapterModeCode != manifest.expectedAdapterModeCode) {
                    return IntakeVerdict.reject("adapterModeCode mismatch inside frozen PPO chunk");
                }
                if (!Float.isFinite(r.oldLogProb) || !Float.isFinite(r.criticValue) || !Float.isFinite(r.reward)) {
                    return IntakeVerdict.reject("Non-finite scalar field in record");
                }
                float[] obs = r.obs6();
                float[] bias = r.heritableLogitBias6();
                float[] delta = r.adapterDelta6();
                float[] probs = r.probs6();
                for (int a = 0; a < BioLabLpbt2Store.ACTIONS; a++) {
                    if (!Float.isFinite(obs[a]) || !Float.isFinite(bias[a])
                            || !Float.isFinite(delta[a]) || !Float.isFinite(probs[a])) {
                        return IntakeVerdict.reject("Non-finite NaN/Inf value in record vectors");
                    }
                }

                // 1. Evaluate via the SINGLE shared StudentPolicyNet (exact float32 accumulation)
                NativeEval eval = evaluateSharedPolicy(manifest.basePolicy, obs);

                // 2. Verify criticValue
                double cErr = Math.abs((double) r.criticValue - (double) eval.criticValue);
                if (!Double.isFinite(cErr) || !(cErr <= CRITIC_VERIFY_TOL)) {
                    return IntakeVerdict.reject("Unbound/mismatched criticValue: " + r.criticValue
                            + " vs expected " + eval.criticValue);
                }

                // 3. Recompute adapterDelta[6] using exact JS rank-major layout w[r * 6 + a]
                float[] expectedDelta = manifest.frozenSnapshot.computeExpectedDelta6(
                        r.adapterModeCode, r.lineageId, r.colonyId, r.roleId, eval.proj4);
                for (int a = 0; a < BioLabLpbt2Store.ACTIONS; a++) {
                    double dErr = Math.abs((double) delta[a] - (double) expectedDelta[a]);
                    if (!Double.isFinite(dErr) || !(dErr <= DELTA_VERIFY_TOL)) {
                        return IntakeVerdict.reject("Adapter delta mismatch at action " + a + ": "
                                + delta[a] + " vs " + expectedDelta[a]);
                    }
                    if (dErr > maxDeltaErr) maxDeltaErr = dErr;
                }

                // 4. Recompute masked softmax probs[6] & oldLogProb
                float[] expectedProbs = computeMaskedSoftmax(eval.rawLogits6, bias, expectedDelta, r.actionMask);
                for (int a = 0; a < BioLabLpbt2Store.ACTIONS; a++) {
                    double pErr = Math.abs((double) probs[a] - (double) expectedProbs[a]);
                    if (!Double.isFinite(pErr) || !(pErr <= PROB_VERIFY_TOL)) {
                        return IntakeVerdict.reject("Unbound/mismatched action prob at " + a + ": "
                                + probs[a] + " vs expected " + expectedProbs[a]);
                    }
                    if (pErr > maxProbErr) maxProbErr = pErr;
                }
                if (!(expectedProbs[r.action] > 0f)) {
                    return IntakeVerdict.reject("Selected action has zero expected probability");
                }
                double lErr = Math.abs((double) r.oldLogProb - Math.log(expectedProbs[r.action]));
                if (!Double.isFinite(lErr) || !(lErr <= BioLabLpbt2Store.LOGP_TOL)) {
                    return IntakeVerdict.reject("oldLogProb mismatch against recomputed policy prob");
                }

                if (cErr > maxCriticErr) maxCriticErr = cErr;
                if (lErr > maxLogpErr) maxLogpErr = lErr;
                if (r.terminal) terminals++;
                staged.add(r);
                totalRecs++;
            }
            acceptedChunks++;
        }
        if (totalRecs < MIN_PPO_TRANSITIONS) {
            return IntakeVerdict.reject("Insufficient frozen transitions for PPO: " + totalRecs + " < " + MIN_PPO_TRANSITIONS);
        }
        if (outEligibleRecords != null) {
            outEligibleRecords.addAll(staged);
        }
        return IntakeVerdict.ok(acceptedChunks, totalRecs, terminals, maxProbErr, maxLogpErr, maxDeltaErr, maxCriticErr);
    }
}
