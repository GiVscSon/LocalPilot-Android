package org.localpilot.shared;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;

/**
 * Persistent crash-safe binary storage for Microcosm v7.1.2 biological experience (LPBT2).
 * Target branch: feat/biolab-lpbt2-store-20261201 (on top of PR #222; does not modify PR #222).
 *
 * Hardened in v7.1.2 against ALL audit defects:
 * 1. MID_HEADER_CORRUPTION: fail-closed IOException, zero truncation.
 * 2. FLAGS_UNCHECKSUMMED: frameSha256 hashes all 88B chunk metadata + payload.
 * 3. COMPLETE_TRAILER_CORRUPTION: once a chunk has full frameLen bytes present on disk,
 *    ANY END2 trailer or frameSha256 mismatch throws IOException WITHOUT truncating the file.
 *    Automatic tail truncation is strictly limited to genuinely incomplete writes (remaining < frameLen).
 * 4. MUTATED_NAN: Record and Chunk are strictly immutable (private arrays with defensive copies).
 */
public final class BioLabLpbt2Store {
    public static final int FILE_MAGIC = 0x4c504232;   // "LPB2"
    public static final int FORMAT_VERSION = 2;
    public static final int DOMAIN_TAG = 0x42494f37;   // "BIO7" (strictly isolated from NES)
    public static final int CHUNK_MAGIC = 0x43484b32;  // "CHK2"
    public static final int CHUNK_END = 0x454e4432;    // "END2"

    public static final int FILE_HEADER_BYTES = 44;
    public static final int CHUNK_META_BYTES = 88;
    public static final int CHUNK_HEADER_BYTES = 120;
    public static final int RECORD_BYTES = 128;        // 124B body + 4B IEEE CRC32
    public static final int CHUNK_TRAILER_BYTES = 4;
    public static final int MAX_RECORDS_PER_CHUNK = 4096;
    public static final long MAX_SINGLE_CHUNK_FRAME_BYTES =
            (long) CHUNK_HEADER_BYTES + (long) MAX_RECORDS_PER_CHUNK * RECORD_BYTES + CHUNK_TRAILER_BYTES;
    public static final long DEFAULT_MAX_FILE_BYTES = 32L * 1024L * 1024L;

    public static final int FLAG_ADAPTERS_FROZEN = 1 << 0;
    public static final int FLAG_PPO_ELIGIBLE = 1 << 1;
    public static final int FLAG_NATIVE_BACKEND = 1 << 2;

    public static final String DOMAIN_ID = "BIOLAB_MICROCOSM_V7";
    public static final int OBS_DIM = 6;
    public static final int ACTIONS = 6;
    public static final float PROB_TOL = 1e-5f;
    public static final float LOGP_TOL = 1e-5f;

    /**
     * Strictly immutable biological transition record.
     */
    public static final class Record {
        public final int tick;
        public final int lineageId;
        public final int colonyId;
        public final int roleId;           // 0..3
        public final int actionMask;       // 1..63
        public final int action;           // 0..5
        public final boolean terminal;
        public final boolean nativeBackend;
        public final boolean frozenSnapshot;
        public final int adapterModeCode;  // 0=off, 1=individual, 2=collective_sham, 3=collective_roles
        private final float[] obs6;
        private final float[] heritableLogitBias6;
        private final float[] adapterDelta6;
        private final float[] probs6;
        public final float oldLogProb;
        public final float criticValue;
        public final float reward;

        public Record(int tick, int lineageId, int colonyId, int roleId, int actionMask,
                      int action, boolean terminal, boolean nativeBackend, boolean frozenSnapshot,
                      int adapterModeCode, float[] obs6, float[] heritableLogitBias6,
                      float[] adapterDelta6, float[] probs6, float oldLogProb,
                      float criticValue, float reward) {
            if (tick < 0 || lineageId < 0 || colonyId < 0) {
                throw new IllegalArgumentException("Negative tick/lineageId/colonyId");
            }
            if (roleId < 0 || roleId > 3) {
                throw new IllegalArgumentException("Invalid roleId (0..3): " + roleId);
            }
            if (actionMask <= 0 || actionMask > 63) {
                throw new IllegalArgumentException("Invalid actionMask (1..63): " + actionMask);
            }
            if (action < 0 || action >= ACTIONS || (actionMask & (1 << action)) == 0) {
                throw new IllegalArgumentException("Chosen action not legal under actionMask");
            }
            if (adapterModeCode < 0 || adapterModeCode > 3) {
                throw new IllegalArgumentException("Invalid adapterModeCode: " + adapterModeCode);
            }
            if (obs6 == null || obs6.length != OBS_DIM
                    || heritableLogitBias6 == null || heritableLogitBias6.length != ACTIONS
                    || adapterDelta6 == null || adapterDelta6.length != ACTIONS
                    || probs6 == null || probs6.length != ACTIONS) {
                throw new IllegalArgumentException("Invalid 6-element vector lengths");
            }
            if (!Float.isFinite(oldLogProb) || !Float.isFinite(criticValue) || !Float.isFinite(reward)) {
                throw new IllegalArgumentException("Non-finite scalar field");
            }
            double probSum = 0.0;
            for (int a = 0; a < ACTIONS; a++) {
                if (!Float.isFinite(obs6[a]) || !Float.isFinite(heritableLogitBias6[a])
                        || !Float.isFinite(adapterDelta6[a]) || !Float.isFinite(probs6[a])) {
                    throw new IllegalArgumentException("Non-finite vector element at " + a);
                }
                if (!(probs6[a] >= 0f && probs6[a] <= 1.0001f)) {
                    throw new IllegalArgumentException("Probability out of range: " + probs6[a]);
                }
                boolean legal = (actionMask & (1 << a)) != 0;
                if (!legal && probs6[a] > 1e-7f) {
                    throw new IllegalArgumentException("Non-zero probability on illegal action " + a);
                }
                if ((adapterModeCode == 0 || adapterModeCode == 2) && Math.abs(adapterDelta6[a]) > 1e-7f) {
                    throw new IllegalArgumentException("Non-zero adapterDelta in off/sham mode");
                }
                probSum += probs6[a];
            }
            if (!Double.isFinite(probSum) || !(Math.abs(probSum - 1.0) <= PROB_TOL)) {
                throw new IllegalArgumentException("Action probabilities do not sum to 1.0: " + probSum);
            }
            if (!(probs6[action] > 0f)) {
                throw new IllegalArgumentException("Selected action probability must be > 0");
            }
            double expectedLogp = Math.log(probs6[action]);
            if (!Double.isFinite(expectedLogp) || !(Math.abs(oldLogProb - expectedLogp) <= LOGP_TOL)) {
                throw new IllegalArgumentException("oldLogProb mismatch: " + oldLogProb + " vs " + expectedLogp);
            }
            this.tick = tick;
            this.lineageId = lineageId;
            this.colonyId = colonyId;
            this.roleId = roleId;
            this.actionMask = actionMask;
            this.action = action;
            this.terminal = terminal;
            this.nativeBackend = nativeBackend;
            this.frozenSnapshot = frozenSnapshot;
            this.adapterModeCode = adapterModeCode;
            this.obs6 = obs6.clone();
            this.heritableLogitBias6 = heritableLogitBias6.clone();
            this.adapterDelta6 = adapterDelta6.clone();
            this.probs6 = probs6.clone();
            this.oldLogProb = oldLogProb;
            this.criticValue = criticValue;
            this.reward = reward;
        }

        public float[] obs6() { return obs6.clone(); }
        public float[] heritableLogitBias6() { return heritableLogitBias6.clone(); }
        public float[] adapterDelta6() { return adapterDelta6.clone(); }
        public float[] probs6() { return probs6.clone(); }
        public float obs(int i) { return obs6[i]; }
        public float heritableLogitBias(int i) { return heritableLogitBias6[i]; }
        public float adapterDelta(int i) { return adapterDelta6[i]; }
        public float prob(int i) { return probs6[i]; }
    }

    /**
     * Strictly immutable chunk container.
     */
    public static final class Chunk {
        public final int chunkSeq;
        public final int sessionId;
        public final int flags;
        private final byte[] policySha256;
        private final byte[] adapterStateSha256;
        private final List<Record> records;

        public Chunk(int sessionId, int flags, byte[] policySha256, byte[] adapterStateSha256,
                     List<Record> records) {
            this(0, sessionId, flags, policySha256, adapterStateSha256, records);
        }

        public Chunk(int chunkSeq, int sessionId, int flags, byte[] policySha256,
                     byte[] adapterStateSha256, List<Record> records) {
            if (chunkSeq < 0) {
                throw new IllegalArgumentException("Negative chunkSeq: " + chunkSeq);
            }
            if (policySha256 == null || policySha256.length != 32) {
                throw new IllegalArgumentException("policySha256 must be 32 bytes");
            }
            if (adapterStateSha256 == null || adapterStateSha256.length != 32) {
                throw new IllegalArgumentException("adapterStateSha256 must be 32 bytes");
            }
            if (records == null || records.isEmpty() || records.size() > MAX_RECORDS_PER_CHUNK) {
                throw new IllegalArgumentException("Chunk record count out of range (1..4096)");
            }
            for (Record r : records) {
                if (r == null) throw new IllegalArgumentException("Null record in chunk");
            }
            this.chunkSeq = chunkSeq;
            this.sessionId = sessionId;
            this.flags = flags;
            this.policySha256 = policySha256.clone();
            this.adapterStateSha256 = adapterStateSha256.clone();
            this.records = Collections.unmodifiableList(new ArrayList<>(records));
        }

        public byte[] policySha256() { return policySha256.clone(); }
        public byte[] adapterStateSha256() { return adapterStateSha256.clone(); }
        public List<Record> records() { return records; }
        public boolean isAdaptersFrozen() { return (flags & FLAG_ADAPTERS_FROZEN) != 0; }
        public boolean isPpoEligible() { return (flags & FLAG_PPO_ELIGIBLE) != 0; }
    }

    public static final class RecoveryReport {
        public final int validChunks;
        public final long validRecords;
        public final long validBytes;
        public final long truncatedBytes;
        public final boolean recoveredFromTornTail;

        public RecoveryReport(int validChunks, long validRecords, long validBytes,
                              long truncatedBytes, boolean recoveredFromTornTail) {
            this.validChunks = validChunks;
            this.validRecords = validRecords;
            this.validBytes = validBytes;
            this.truncatedBytes = truncatedBytes;
            this.recoveredFromTornTail = recoveredFromTornTail;
        }
    }

    private final File logFile;
    private final long maxFileBytes;

    public BioLabLpbt2Store(File appFilesDir) {
        this(appFilesDir, DEFAULT_MAX_FILE_BYTES);
    }

    public BioLabLpbt2Store(File appFilesDir, long maxFileBytes) {
        if (appFilesDir == null) throw new IllegalArgumentException("appFilesDir required");
        if (maxFileBytes < FILE_HEADER_BYTES + CHUNK_HEADER_BYTES + RECORD_BYTES + CHUNK_TRAILER_BYTES) {
            throw new IllegalArgumentException("maxFileBytes too small: " + maxFileBytes);
        }
        File dir = new File(appFilesDir, "biolab-lpbt2");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("Cannot create isolated biolab-lpbt2 dir: " + dir);
        }
        this.logFile = new File(dir, "biolab-experience.lpbt2");
        this.maxFileBytes = maxFileBytes;
    }

    public File logFile() { return logFile; }
    public long maxFileBytes() { return maxFileBytes; }

    public synchronized int appendChunk(String domainId, Chunk chunk, BooleanSupplier cancelled)
            throws IOException {
        if (!DOMAIN_ID.equals(domainId)) {
            throw new IllegalArgumentException("NES/cross-domain isolation violation: " + domainId);
        }
        checkNotCancelled(cancelled);

        boolean needsHeader = !logFile.exists() || logFile.length() == 0L;
        int nextSeq = needsHeader ? 0 : countValidChunksFast();
        Chunk sequenced = new Chunk(nextSeq, chunk.sessionId, chunk.flags,
                chunk.policySha256(), chunk.adapterStateSha256(), chunk.records());
        byte[] frameBytes = encodeChunkFrame(sequenced);
        checkNotCancelled(cancelled);

        long currentLen = needsHeader ? FILE_HEADER_BYTES : logFile.length();
        long projected = currentLen + frameBytes.length;
        if (projected > maxFileBytes) {
            throw new IOException("LPBT2 store size cap exceeded: " + projected + " > " + maxFileBytes);
        }
        try (FileOutputStream fos = new FileOutputStream(logFile, !needsHeader)) {
            if (needsHeader) {
                fos.write(encodeFileHeader(System.currentTimeMillis(), maxFileBytes));
            }
            checkNotCancelled(cancelled);
            fos.write(frameBytes);
            fos.flush();
            fos.getFD().sync();
        }
        return sequenced.records().size();
    }

    /**
     * Scans LPBT2 file from offset 0, verifies header, monotonic chunkSeq, full-frame SHA-256
     * (covering ALL chunk metadata + payload), per-record CRC32, and END2 trailer.
     *
     * STRICT FAIL-CLOSED POLICY (Fixes MID_HEADER_CORRUPTION and COMPLETE_TRAILER_CORRUPTION):
     * - Automatic truncation is permitted ONLY when remaining bytes at EOF are strictly shorter
     *   than the declared frame length (genuine incomplete trailing write) and no subsequent
     *   chunk marker exists.
     * - Once all frameLen bytes of a chunk are present on disk, ANY mismatch in END2 trailer,
     *   frameSha256, or record CRC32 throws IOException WITHOUT modifying or truncating the file.
     */
    public synchronized RecoveryReport verifyAndRecover() throws IOException {
        if (!logFile.exists() || logFile.length() == 0L) {
            return new RecoveryReport(0, 0L, 0L, 0L, false);
        }
        byte[] all = readAllBytes(logFile);
        long fileLen = all.length;
        if (fileLen < FILE_HEADER_BYTES) {
            throw new IOException("Corrupt/truncated LPBT2 file header: " + fileLen + " bytes");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(all))) {
            int magic = in.readInt();
            int version = in.readInt();
            int domain = in.readInt();
            in.readLong();
            in.readLong();
            byte[] res = new byte[16];
            in.readFully(res);
            if (magic != FILE_MAGIC || version != FORMAT_VERSION || domain != DOMAIN_TAG) {
                throw new IOException("Invalid LPBT2 header or non-BioLab domain tag");
            }
        }

        int validChunks = 0;
        long validRecords = 0L;
        int pos = FILE_HEADER_BYTES;
        boolean tornTail = false;

        while (pos < all.length) {
            int remaining = all.length - pos;
            if (remaining < CHUNK_HEADER_BYTES + CHUNK_TRAILER_BYTES) {
                // Genuine incomplete trailing chunk header at EOF
                tornTail = true;
                break;
            }
            int cMagic = readIntBE(all, pos);
            int cSeq = readIntBE(all, pos + 4);
            int recCount = readIntBE(all, pos + 12);
            int payloadBytes = readIntBE(all, pos + 84);

            boolean headerValid = (cMagic == CHUNK_MAGIC)
                    && (cSeq == validChunks)
                    && (recCount >= 1 && recCount <= MAX_RECORDS_PER_CHUNK)
                    && (payloadBytes == recCount * RECORD_BYTES);

            if (!headerValid) {
                if (remaining > MAX_SINGLE_CHUNK_FRAME_BYTES || hasSubsequentChunkMarker(all, pos + 4)) {
                    throw new IOException("Mid-file LPBT2 chunk header corruption at offset " + pos);
                }
                throw new IOException("Corrupt LPBT2 chunk header at offset " + pos);
            }

            long frameLenLong = (long) CHUNK_HEADER_BYTES + payloadBytes + CHUNK_TRAILER_BYTES;
            if (remaining < frameLenLong) {
                if (hasSubsequentChunkMarker(all, pos + 4)) {
                    throw new IOException("Mid-file LPBT2 truncated frame before subsequent chunk at offset " + pos);
                }
                // Genuine incomplete trailing write at EOF -> safe to truncate to pos
                tornTail = true;
                break;
            }

            // Full frameLen bytes are present on disk: ANY checksum or END2 trailer mismatch is corruption -> FAIL CLOSED!
            int frameLen = (int) frameLenLong;
            byte[] expectedFrameSha = Arrays.copyOfRange(all, pos + CHUNK_META_BYTES, pos + CHUNK_HEADER_BYTES);
            byte[] actualFrameSha = computeFrameSha256(all, pos, payloadBytes);
            int endMagic = readIntBE(all, pos + CHUNK_HEADER_BYTES + payloadBytes);

            if (endMagic != CHUNK_END) {
                throw new IOException("LPBT2 complete chunk END2 trailer corruption at offset " + pos);
            }
            if (!MessageDigest.isEqual(actualFrameSha, expectedFrameSha)) {
                throw new IOException("LPBT2 chunk metadata/payload SHA-256 mismatch at offset " + pos);
            }

            byte[] payload = Arrays.copyOfRange(all, pos + CHUNK_HEADER_BYTES, pos + CHUNK_HEADER_BYTES + payloadBytes);
            decodeAndValidateRecords(payload, recCount);
            validChunks++;
            validRecords += recCount;
            pos += frameLen;
        }

        long truncated = fileLen - pos;
        if (tornTail && truncated > 0L) {
            truncateFile(pos);
        }
        return new RecoveryReport(validChunks, validRecords, pos, truncated, tornTail && truncated > 0L);
    }

    public synchronized List<Chunk> readAllChunks() throws IOException {
        List<Chunk> chunks = new ArrayList<>();
        if (!logFile.exists() || logFile.length() == 0L) return chunks;
        byte[] all = readAllBytes(logFile);
        if (all.length < FILE_HEADER_BYTES) {
            throw new IOException("Truncated LPBT2 file header");
        }
        if (readIntBE(all, 0) != FILE_MAGIC
                || readIntBE(all, 4) != FORMAT_VERSION
                || readIntBE(all, 8) != DOMAIN_TAG) {
            throw new IOException("Invalid LPBT2 header");
        }
        int pos = FILE_HEADER_BYTES;
        int expectedSeq = 0;
        while (pos < all.length) {
            if (all.length - pos < CHUNK_HEADER_BYTES + CHUNK_TRAILER_BYTES) {
                throw new IOException("Truncated LPBT2 chunk at " + pos);
            }
            if (readIntBE(all, pos) != CHUNK_MAGIC) {
                throw new IOException("Bad CHUNK_MAGIC at " + pos);
            }
            int chunkSeq = readIntBE(all, pos + 4);
            if (chunkSeq != expectedSeq) {
                throw new IOException("Non-monotonic chunkSeq at " + pos + ": " + chunkSeq + " != " + expectedSeq);
            }
            int sessionId = readIntBE(all, pos + 8);
            int recCount = readIntBE(all, pos + 12);
            int flags = readIntBE(all, pos + 16);
            byte[] policySha = Arrays.copyOfRange(all, pos + 20, pos + 52);
            byte[] adapterSha = Arrays.copyOfRange(all, pos + 52, pos + 84);
            int payloadBytes = readIntBE(all, pos + 84);
            byte[] expectedFrameSha = Arrays.copyOfRange(all, pos + CHUNK_META_BYTES, pos + CHUNK_HEADER_BYTES);

            if (recCount < 1 || recCount > MAX_RECORDS_PER_CHUNK || payloadBytes != recCount * RECORD_BYTES) {
                throw new IOException("Corrupt LPBT2 chunk size at " + pos);
            }
            long frameLenLong = (long) CHUNK_HEADER_BYTES + payloadBytes + CHUNK_TRAILER_BYTES;
            if (all.length - pos < frameLenLong) {
                throw new IOException("Truncated LPBT2 chunk payload at " + pos);
            }
            int endMagic = readIntBE(all, pos + CHUNK_HEADER_BYTES + payloadBytes);
            byte[] actualFrameSha = computeFrameSha256(all, pos, payloadBytes);
            if (endMagic != CHUNK_END || !MessageDigest.isEqual(actualFrameSha, expectedFrameSha)) {
                throw new IOException("LPBT2 frame SHA-256 (metadata+payload) or END2 mismatch at " + pos);
            }
            byte[] payload = Arrays.copyOfRange(all, pos + CHUNK_HEADER_BYTES, pos + CHUNK_HEADER_BYTES + payloadBytes);
            List<Record> recs = decodeAndValidateRecords(payload, recCount);
            chunks.add(new Chunk(chunkSeq, sessionId, flags, policySha, adapterSha, recs));
            pos += (int) frameLenLong;
            expectedSeq++;
        }
        return chunks;
    }

    private int countValidChunksFast() throws IOException {
        return readAllChunks().size();
    }

    private static boolean hasSubsequentChunkMarker(byte[] buf, int start) {
        int limit = buf.length - 4;
        for (int i = start; i <= limit; i++) {
            int w = readIntBE(buf, i);
            if (w == CHUNK_MAGIC || w == CHUNK_END) {
                return true;
            }
        }
        return false;
    }

    private void truncateFile(long newSize) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(logFile, "rw")) {
            raf.setLength(newSize);
            raf.getFD().sync();
        }
    }

    private static byte[] readAllBytes(File f) throws IOException {
        long len = f.length();
        if (len > Integer.MAX_VALUE) throw new IOException("File too large: " + len);
        byte[] out = new byte[(int) len];
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 32768))) {
            in.readFully(out);
        }
        return out;
    }

    private static int readIntBE(byte[] b, int off) {
        return ((b[off] & 0xFF) << 24)
                | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8)
                | (b[off + 3] & 0xFF);
    }

    private static byte[] computeFrameSha256(byte[] buf, int chunkStart, int payloadBytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(buf, chunkStart, CHUNK_META_BYTES);
            md.update(buf, chunkStart + CHUNK_HEADER_BYTES, payloadBytes);
            return md.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static byte[] encodeFileHeader(long createdEpochMs, long maxBytesCap) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(FILE_HEADER_BYTES);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(FILE_MAGIC);
            out.writeInt(FORMAT_VERSION);
            out.writeInt(DOMAIN_TAG);
            out.writeLong(createdEpochMs);
            out.writeLong(maxBytesCap);
            out.write(new byte[16]);
        }
        return baos.toByteArray();
    }

    private static byte[] encodeChunkFrame(Chunk chunk) throws IOException {
        List<Record> recs = chunk.records();
        int payloadBytes = recs.size() * RECORD_BYTES;
        ByteArrayOutputStream payloadOut = new ByteArrayOutputStream(payloadBytes);
        try (DataOutputStream out = new DataOutputStream(payloadOut)) {
            for (Record r : recs) {
                byte[] rec124 = encodeRecordBody124(r);
                CRC32 crc = new CRC32();
                crc.update(rec124);
                out.write(rec124);
                out.writeInt((int) crc.getValue());
            }
        }
        byte[] payload = payloadOut.toByteArray();

        ByteArrayOutputStream metaOut = new ByteArrayOutputStream(CHUNK_META_BYTES);
        try (DataOutputStream out = new DataOutputStream(metaOut)) {
            out.writeInt(CHUNK_MAGIC);
            out.writeInt(chunk.chunkSeq);
            out.writeInt(chunk.sessionId);
            out.writeInt(recs.size());
            out.writeInt(chunk.flags);
            out.write(chunk.policySha256());
            out.write(chunk.adapterStateSha256());
            out.writeInt(payloadBytes);
        }
        byte[] meta = metaOut.toByteArray();
        if (meta.length != CHUNK_META_BYTES) {
            throw new IllegalStateException("Unexpected CHUNK_META_BYTES: " + meta.length);
        }

        byte[] frameSha;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(meta);
            md.update(payload);
            frameSha = md.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }

        ByteArrayOutputStream frameOut = new ByteArrayOutputStream(
                CHUNK_HEADER_BYTES + payloadBytes + CHUNK_TRAILER_BYTES);
        try (DataOutputStream out = new DataOutputStream(frameOut)) {
            out.write(meta);
            out.write(frameSha);
            out.write(payload);
            out.writeInt(CHUNK_END);
        }
        return frameOut.toByteArray();
    }

    private static byte[] encodeRecordBody124(Record r) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(124);
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeInt(r.tick);
            out.writeInt(r.lineageId);
            out.writeInt(r.colonyId);
            out.writeByte(r.roleId & 0xFF);
            out.writeByte(r.actionMask & 0x3F);
            out.writeByte(r.action & 0xFF);
            int flags = (r.terminal ? 0x80 : 0)
                    | (r.nativeBackend ? 0x40 : 0)
                    | (r.frozenSnapshot ? 0x20 : 0)
                    | (r.adapterModeCode & 0x0F);
            out.writeByte(flags);
            for (int i = 0; i < OBS_DIM; i++) out.writeFloat(r.obs(i));
            for (int i = 0; i < ACTIONS; i++) out.writeFloat(r.heritableLogitBias(i));
            for (int i = 0; i < ACTIONS; i++) out.writeFloat(r.adapterDelta(i));
            for (int i = 0; i < ACTIONS; i++) out.writeFloat(r.prob(i));
            out.writeFloat(r.oldLogProb);
            out.writeFloat(r.criticValue);
            out.writeFloat(r.reward);
        }
        return baos.toByteArray();
    }

    private static List<Record> decodeAndValidateRecords(byte[] payload, int count) throws IOException {
        List<Record> out = new ArrayList<>(count);
        for (int idx = 0; idx < count; idx++) {
            int off = idx * RECORD_BYTES;
            CRC32 crc = new CRC32();
            crc.update(payload, off, 124);
            int expectedCrc = (int) crc.getValue();
            int actualCrc = readIntBE(payload, off + 124);
            if (expectedCrc != actualCrc) {
                throw new IOException("LPBT2 record CRC32 mismatch at record " + idx);
            }
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload, off, 124))) {
                int tick = in.readInt();
                int lineageId = in.readInt();
                int colonyId = in.readInt();
                int roleId = in.readUnsignedByte();
                int actionMask = in.readUnsignedByte();
                int action = in.readUnsignedByte();
                int flags = in.readUnsignedByte();
                boolean terminal = (flags & 0x80) != 0;
                boolean nativeBackend = (flags & 0x40) != 0;
                boolean frozenSnapshot = (flags & 0x20) != 0;
                int modeCode = flags & 0x0F;
                float[] obs6 = new float[OBS_DIM];
                float[] bias6 = new float[ACTIONS];
                float[] delta6 = new float[ACTIONS];
                float[] probs6 = new float[ACTIONS];
                for (int i = 0; i < OBS_DIM; i++) obs6[i] = in.readFloat();
                for (int i = 0; i < ACTIONS; i++) bias6[i] = in.readFloat();
                for (int i = 0; i < ACTIONS; i++) delta6[i] = in.readFloat();
                for (int i = 0; i < ACTIONS; i++) probs6[i] = in.readFloat();
                float oldLogProb = in.readFloat();
                float criticValue = in.readFloat();
                float reward = in.readFloat();
                out.add(new Record(tick, lineageId, colonyId, roleId, actionMask, action,
                        terminal, nativeBackend, frozenSnapshot, modeCode, obs6, bias6, delta6,
                        probs6, oldLogProb, criticValue, reward));
            }
        }
        return out;
    }

    private static void checkNotCancelled(BooleanSupplier cancelled) {
        if ((cancelled != null && cancelled.getAsBoolean()) || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("BioLab STOP");
        }
    }

    public static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static byte[] frozenProofSha256(byte[] policySha256, byte[] adapterStateSha256) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update("LPBT2_FROZEN_PROOF_V1".getBytes(StandardCharsets.UTF_8));
            md.update(policySha256);
            md.update(adapterStateSha256);
            return md.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static boolean shaEquals(byte[] a, byte[] b) {
        return a != null && b != null && a.length == 32 && b.length == 32 && Arrays.equals(a, b);
    }
}
