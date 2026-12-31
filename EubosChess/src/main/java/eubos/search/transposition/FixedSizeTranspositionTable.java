package eubos.search.transposition;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;

import eubos.main.EubosEngineMain;
import eubos.position.Move;

public class FixedSizeTranspositionTable implements ITranspositionAccessor {

    public static final long BYTES_HASHMAP_ZOBRIST_KEY = 8L;
    public static final long BYTES_TRANSPOSTION_ELEMENT = 8L;
    public static final long BYTES_PER_TRANSPOSITION = BYTES_TRANSPOSTION_ELEMENT + BYTES_HASHMAP_ZOBRIST_KEY;

    public static final long BYTES_PER_MEGABYTE = 1_048_576L;
    public static final long MBYTES_DEFAULT_HASH_SIZE = 256L;

    static final int RANGE_TO_SEARCH = 10;
    static final boolean USE_ALWAYS_REPLACE = (RANGE_TO_SEARCH <= 1);

    private long[] transposition_table = null;
    private long[] hashes = null;
    private long tableSize = 0;
    long maxTableSize = 0;
    private long mask = 0;

    long numHits = 0;
    long numMisses = 0;
    long numOverwritten = 0;

    boolean isSinglethreaded = true;

    TranspositionTableCleaner currentCleaner = null;

    public FixedSizeTranspositionTable() {
        this(MBYTES_DEFAULT_HASH_SIZE, 1);
    }

    public FixedSizeTranspositionTable(long hashSizeMBytes, int numThreads) {
        long hashSizeElements = (hashSizeMBytes * BYTES_PER_MEGABYTE) / BYTES_PER_TRANSPOSITION;

        if (EubosEngineMain.ENABLE_TT_DIAGNOSTIC_LOGGING) {
            if (EubosEngineMain.ENABLE_LOGGING) {
                EubosEngineMain.logger.fine(String.format(
                        "Hash dimensions requestedSizeMBytes=%d BYTES_PER_TRANSPOSITION=%d, maxSizeElements=%d",
                        hashSizeMBytes, BYTES_PER_TRANSPOSITION, hashSizeElements));
            }
        }

        hashSizeElements &= Integer.MAX_VALUE;
        if (EubosEngineMain.ENABLE_TT_DIMENSIONED_TO_POWER_OF_TWO) {
            int highestBit = (int) Long.highestOneBit(hashSizeElements);
            mask = highestBit - 1;
            transposition_table = new long[highestBit];
            hashes = new long[highestBit];
            tableSize = 0;
            maxTableSize = highestBit;
        } else {
            int length = (int) hashSizeElements;
            transposition_table = new long[length];
            hashes = new long[length];
            tableSize = 0;
            maxTableSize = length;
        }

        if (numThreads > 1) {
            isSinglethreaded = false;
        }
    }

    public synchronized long getTransposition(long hashCode) {
        if (EubosEngineMain.ENABLE_TRANSPOSITION_TABLE) {
            if (hashCode == 0L)
                return 0L; // To prune entries we have to give up on entry 0
            int index = (int) (EubosEngineMain.ENABLE_TT_DIMENSIONED_TO_POWER_OF_TWO ? hashCode & mask
                    : Long.remainderUnsigned(hashCode, maxTableSize));
            if (USE_ALWAYS_REPLACE) {
                if (hashes[index] == hashCode) {
                    if (EubosEngineMain.ENABLE_TT_DIAGNOSTIC_LOGGING) {
                        numHits++;
                    }
                    return transposition_table[index];
                }
            } else {
                for (int i = index; (i < index + RANGE_TO_SEARCH) && (i < maxTableSize); i++) {
                    if (hashes[i] == hashCode) {
                        if (EubosEngineMain.ENABLE_TT_DIAGNOSTIC_LOGGING) {
                            numHits++;
                        }
                        return transposition_table[i];
                    }
                }
            }
            if (EubosEngineMain.ENABLE_TT_DIAGNOSTIC_LOGGING) {
                numMisses++;
            }
        }
        return 0L;
    }

    private volatile int currentAge = 0;

    private static int AGE_GUARD_MASK = 0x3f;

    private static int getAgeDifference(int currentAge, int entryAge) {
        return (currentAge - entryAge) & AGE_GUARD_MASK;
    }

    static boolean isOlder(int currentAge, int entryAge) {
        int difference = getAgeDifference(currentAge, entryAge);
        return difference > 32;
    }

    static boolean isNewer(int currentAge, int entryAge) {
        int difference = getAgeDifference(currentAge, entryAge);
        return difference > 0 && difference < 32;
    }

    private static int getAgeDelta(int now, int entryData) {
        int d = getAgeDifference(now, entryData);
        return (d > 32) ? 0 : d;
    }

    private static final int AGE_PENALTY_PER_UNIT = 4;

    private static int relevance(long trans, int now) {
        return Transposition.getDepthSearchedInPly(trans)
                - AGE_PENALTY_PER_UNIT * getAgeDelta(now, Transposition.getAge(trans));
    }

    private int createAgeFromMoveNumber(int moveNumber) {
        return moveNumber / 4;
    }

    private int getAdjustedAge(int age, int depth) {
        return (age + (depth / 8)) & 0x3f; // 8, because age is quantized by 4 moves, 2 plies per move.
    }

    void putTransposition(long hashCode, long trans, int move_number) {
        currentAge = move_number >> 2;
        putTransposition(hashCode, trans);
    }

    public synchronized void putTransposition(long hashCode, long trans) {
        if (EubosEngineMain.ENABLE_TRANSPOSITION_TABLE) {
            if (hashCode == 0)
                return; // can't do anything with 0l
            int index = (int) (EubosEngineMain.ENABLE_TT_DIMENSIONED_TO_POWER_OF_TWO ? hashCode & mask
                    : Long.remainderUnsigned(hashCode, maxTableSize));
            if (EubosEngineMain.ENABLE_ASSERTS)
                assert (trans != 0L);

            if (USE_ALWAYS_REPLACE) {
                hashes[index] = hashCode;
                transposition_table[index] = trans;
                if (EubosEngineMain.ENABLE_TT_DIAGNOSTIC_LOGGING) {
                    numOverwritten++;
                }
                return;
            }

            int now = currentAge;
            int end = (int) Math.min((long) index + RANGE_TO_SEARCH, maxTableSize);
            int victim = -1;
            int firstEmpty = -1;
            int worst = Integer.MAX_VALUE;

            for (int i = index; i < end; i++) {
                long h = hashes[i];
                // If exact hash match, overwrite entry in table
                if (h == hashCode) {
                    if (EubosEngineMain.ENABLE_ASSERTS)
                        assert (transposition_table[i] != 0L);
                    transposition_table[i] = trans;
                    return;
                }
                // Try to find a free slot near the hash index
                if (h == 0L) {
                    if (firstEmpty < 0)
                        firstEmpty = i;
                    continue;
                }
                int rel = relevance(transposition_table[i], now);
                if (rel < worst) {
                    worst = rel;
                    victim = i;
                }
            }
            if (firstEmpty >= 0) {
                tableSize++;
                hashes[firstEmpty] = hashCode;
                transposition_table[firstEmpty] = trans;
            } else if (victim >= 0) {
                if (EubosEngineMain.ENABLE_TT_DIAGNOSTIC_LOGGING) {
                    numOverwritten++;
                }
                hashes[victim] = hashCode;
                transposition_table[victim] = trans;
            }
        }
    }

    public long setTransposition(long hash, long trans, byte new_Depth, short new_score, byte new_bound,
            short new_bestMove, int move_number, short static_eval) {
        if (EubosEngineMain.ENABLE_ASSERTS) {
            assert new_bestMove != Move.NULL_MOVE : "setTransposition best move is null";
        }
        int currentDepth = Transposition.getDepthSearchedInPly(trans);
        if (trans == 0L || currentDepth <= new_Depth) {
            currentAge = move_number >> 2;
            trans = Transposition.valueOf(new_Depth, new_score, new_bound, new_bestMove, move_number >> 2, static_eval);
            if (EubosEngineMain.ENABLE_ASSERTS) {
                long old = Transposition.valueOf(new_Depth, new_score, new_bound, new_bestMove, move_number >> 2);
                old = Transposition.setStaticEval(old, static_eval);
                assert trans == old;
            }
            putTransposition(hash, trans);
        }
        return trans;
    }

    public short getHashUtilisation() {
        return (short) ((tableSize * 1000L) / maxTableSize);
    }

    public synchronized String getDiagnostics() {
        if (EubosEngineMain.ENABLE_TT_DIAGNOSTIC_LOGGING) {
            String output = String.format("hits=%d misses=%d overwrites=%d", numHits, numMisses, numOverwritten);
            resetDiagnostics();
            return output;
        } else {
            return "";
        }
    }

    public synchronized void resetDiagnostics() {
        numOverwritten = numHits = numMisses = 0;
    }

    private static final int PRUNE_CHUNK = 1 << 16;

    private void pruneTable(EubosEngineMain eubos, int moveNumber) {
        try {
            if (EubosEngineMain.ENABLE_TRANSPOSITION_TABLE) {
                int start = getHashUtilisation();
                long numEntries = tableSize;
                int age_datum = createAgeFromMoveNumber(Math.max(0, moveNumber - 2)); // n.b. margin to save too aggressive pruning

                for (int base = 0; base < maxTableSize; base += PRUNE_CHUNK) {
                    synchronized (this) {
                        int end = (int) Math.min((long) base + PRUNE_CHUNK, maxTableSize);
                        for (int i = base; i < end; i++) {
                            if (hashes[i] == 0L || transposition_table[i] == 0L)
                                continue;
                            int transAge = getAdjustedAge(Transposition.getAge(transposition_table[i]),
                                    Transposition.getDepthSearchedInPly(transposition_table[i]));
                            if (isOlder(transAge, age_datum)) {
                                transposition_table[i] = 0L;
                                hashes[i] = 0L;
                                tableSize--;
                            }
                        }
                    }
                }

                eubos.sendInfoString(
                        String.format("TranspositionTableCleaner move %d removed %d (utilisation start %d end %d)",
                                moveNumber, numEntries - tableSize, start, getHashUtilisation()));
            }
        }
        finally {
            currentCleaner = null;
        }
    }

    public void reset() {
        for (int i = 0; i < maxTableSize; i++) {
            hashes[i] = 0L;
            // transposition_table[i] = 0L;
        }
        tableSize = 0;
    }

    public void clearUp(EubosEngineMain eubos, int moveNumber) {
        if (EubosEngineMain.ENABLE_TRANSPOSITION_TABLE) {
            if (getHashUtilisation() < 800)
                return;
            if (currentCleaner == null) {
                EubosEngineMain.logger.info("clearUp TranspositionTable creating");
                currentCleaner = new TranspositionTableCleaner(eubos, moveNumber);
                currentCleaner.start();
            }
        }
    }

    public class TranspositionTableCleaner extends Thread {
        int moveNumber;
        EubosEngineMain eubos;

        public TranspositionTableCleaner(EubosEngineMain eubos, int moveNumber) {
            this.moveNumber = moveNumber;
            this.eubos = eubos;
            this.setName(String.format("TranspositionTableCleaner move=%d", moveNumber));
            Thread.currentThread().setPriority(Thread.NORM_PRIORITY);
        }

        public void run() {
            try {
                pruneTable(eubos, moveNumber);
            } catch (Exception e) {
                handleException(e);
            }
        }

        private void handleException(Exception e) {
            Writer buffer = new StringWriter();
            PrintWriter pw = new PrintWriter(buffer);
            e.printStackTrace(pw);
            String error = String.format("TranspositionTableCleaner crashed with: %s\n%s", e.getMessage(),
                    buffer.toString());
            System.err.println(error);
            EubosEngineMain.logger.severe(error);
        }
    }
}
