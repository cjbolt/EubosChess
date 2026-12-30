package eubos.search.transposition;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import eubos.position.Move;

class FixedSizeTranspositionTableTest {

	FixedSizeTranspositionTable SUT;
	
	@BeforeEach
	public void setUp() {
		SUT = new FixedSizeTranspositionTable();
	}
	
	@Test
	void test_get_empty() {
		assertEquals(0L, SUT.getTransposition(0));
	}
	
	private static long TEST_ZOBRIST_TRUNCATED_HASH = 200L;
	
	private long createCollidingHashCode(long multiple) {
		return (SUT.maxTableSize * multiple) + TEST_ZOBRIST_TRUNCATED_HASH;
	}
	
	private void fullyPopulateIndexRegionSameAge() {
		// Cause a lot of index clashes such that the search window region gets filled up
		for (int i=0; i < FixedSizeTranspositionTable.RANGE_TO_SEARCH; i++) {
			SUT.putTransposition(createCollidingHashCode(i), i+1);
		}
	}
	
	private void fullyPopulateIndexRegionDiffAges() {
		// Cause a lot of index clashes such that the region is filled up
		for (int i=0; i < FixedSizeTranspositionTable.RANGE_TO_SEARCH; i++) {
			long trans = i;
			trans = Transposition.setAge(trans, 1+i);
			SUT.putTransposition(createCollidingHashCode(i), trans);
		}
	}

	@Test
	void test_put_and_get_back() {
		SUT.putTransposition(TEST_ZOBRIST_TRUNCATED_HASH, 12L);
		assertEquals(12L, SUT.getTransposition(TEST_ZOBRIST_TRUNCATED_HASH));
	}

	@Test
	void test_index_clash_low() {
		SUT.putTransposition(1L, 12L);
		SUT.putTransposition(SUT.maxTableSize, 14L); // Causes an indexing clash, but now we use full hash
		assertEquals(12L, SUT.getTransposition(1L)); // First transposition was overwritten
		assertEquals(14L, SUT.getTransposition(SUT.maxTableSize));
	}
	
	@Test
	void test_index_clash() {
		SUT.putTransposition(TEST_ZOBRIST_TRUNCATED_HASH, 12L);
		SUT.putTransposition(createCollidingHashCode(1), 14L);
		// In this example the indexing clash is managed by having free slots below the hash value, in the search window
		assertEquals(12L, SUT.getTransposition(TEST_ZOBRIST_TRUNCATED_HASH));
		assertEquals(14L, SUT.getTransposition(createCollidingHashCode(1)));
	}
	
	@Test
	void test_index_clash_when_region_full_and_same_age_overwrite_first() {
		fullyPopulateIndexRegionSameAge();
		SUT.putTransposition(TEST_ZOBRIST_TRUNCATED_HASH, 0xFFFFL);
		// expect overwrite
		assertEquals(0xFFFFL, SUT.getTransposition(TEST_ZOBRIST_TRUNCATED_HASH));
	}
	
	@Test
	void test_index_clash_when_region_full_and_overwrites_oldest() {
		fullyPopulateIndexRegionDiffAges();
		long test_trans = Transposition.setAge(0xFFFF, 20/4);
		SUT.putTransposition(createCollidingHashCode(10), test_trans);
		// expect overwrite
		assertEquals(test_trans, SUT.getTransposition(createCollidingHashCode(10)));
	}
	
	@Test
	void test_full_window_replaces_oldest() {
		int young_age = 10;
		byte deep_depth = 10;
		int old_age = 2;
		byte shallow_depth = 2;
		int test_now = 11*4;

		short score = 0;
		byte bound = 0;
		short move = (short) Move.NULL_MOVE;

		// Fill table
		byte i = 0;
		SUT.putTransposition(createCollidingHashCode(i), Transposition.valueOf(shallow_depth, score, bound, move, young_age), test_now);
		i += 1;
		score += 1;
		SUT.putTransposition(createCollidingHashCode(i), Transposition.valueOf(shallow_depth, score, bound, move, young_age), test_now);
		i += 1;
		score += 1;
		SUT.putTransposition(createCollidingHashCode(i), Transposition.valueOf(shallow_depth, score, bound, move, young_age), test_now);
		i += 1;
		score += 1;
		SUT.putTransposition(createCollidingHashCode(i), Transposition.valueOf(shallow_depth, score, bound, move, young_age), test_now);
		i += 1;
		score += 1;
		SUT.putTransposition(createCollidingHashCode(i), Transposition.valueOf(shallow_depth, score, bound, move, young_age), test_now);
		i += 1;
		score += 1;
		SUT.putTransposition(createCollidingHashCode(i), Transposition.valueOf(shallow_depth, score, bound, move, young_age), test_now);
		i += 1;
		score += 1;
		SUT.putTransposition(createCollidingHashCode(i), Transposition.valueOf(shallow_depth, score, bound, move, young_age), test_now);
		i += 1;
		score += 1;
		SUT.putTransposition(createCollidingHashCode(i), Transposition.valueOf(shallow_depth, score, bound, move, young_age), test_now);
		i += 1;
		score += 1;
		SUT.putTransposition(createCollidingHashCode(i), Transposition.valueOf(shallow_depth, score, bound, move, young_age), test_now);
		i += 1;
		score += 1;
		long trans_to_replace = Transposition.valueOf(shallow_depth, score, bound, move, old_age);
		SUT.putTransposition(createCollidingHashCode(i), trans_to_replace, test_now);

		// Push in new entry, this will lead to a replacement
		i += 1;
		score += 1;
		long replace_with = Transposition.valueOf(deep_depth, score, bound, move, young_age);
		SUT.putTransposition(createCollidingHashCode(i), replace_with, test_now);

		// Read back and check expected entry was replaced
		assertEquals(0x0, SUT.getTransposition(createCollidingHashCode(9)));
		assertEquals(replace_with, SUT.getTransposition(createCollidingHashCode(10)));
	}
}
