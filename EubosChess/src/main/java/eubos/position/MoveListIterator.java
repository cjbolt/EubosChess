package eubos.position;

import java.util.PrimitiveIterator;
import java.util.function.IntConsumer;

import eubos.board.Piece;
import eubos.main.EubosEngineMain;
import eubos.search.History;
import eubos.search.KillerList;
import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.ints.IntComparator;

public class MoveListIterator implements PrimitiveIterator.OfInt {

	// Set false to fall back to a full up-front sort (for bisecting search behaviour changes)
	private static final boolean LAZY_SORT = true;

	private int [] moves = { Move.NULL_MOVE };
	private int next = 0;
	private int count = 0;
	// Lazy ordering: when non-null, the best remaining move is selected on demand (partial selection sort)
	private IntComparator lazyComparator = null;
	private IntComparator pendingComparator = null;
	
	public MoveAdderPromotions ma_promotions;
	public MoveAdderCaptures ma_captures;
	public QuietMovesWithNoKillers ma_quietNoKillers;
	public QuietMovesConsumingKillers ma_quietConsumeKillers;
		
	public class MoveListPly {
		// Internal state
		int[] moves;
		int moves_index;
		int nextCheckPoint;
		boolean isWhite;

		// Cached data provided from PlySearcher
		boolean needToEscapeMate;
		boolean extendedSearch;
		boolean legal_move_existed;
		int bestMove;
		int[] killers;
		
		public MoveListPly()
		{
			moves = new int[256]; // Max legal moves in a position is 218, allow headroom for pseudo-legal moves and underpromotions
		}
		
		public void initialise(int best, int[] killer_list, boolean inCheck, boolean extended) {
			// Initialise working variables for building the MoveList at this ply
			needToEscapeMate = inCheck;
			extendedSearch = extended;
			killers = killer_list;
			bestMove = best;			
			nextCheckPoint = 0;
			moves_index = 0;
			legal_move_existed = false;
		}
	}
	
	private PositionManager pm;
	private int ordering;
	MoveListPly state;
	int ply;
	History history;
	
	public MoveListIterator(History history, PositionManager pm, int orderMoveList, int ply) {
		this.pm = pm;
		ordering = orderMoveList;
		this.ply = ply;
		state = new MoveListPly();
		this.history = history;
		
		// Create Move Adders
		ma_promotions = new MoveAdderPromotions();
		ma_captures = new MoveAdderCaptures();
		ma_quietNoKillers = new QuietMovesWithNoKillers();
		ma_quietConsumeKillers = new QuietMovesConsumingKillers();
	}
	
	public MoveListIterator initialise(int best, int[] killer_list, boolean inCheck, boolean extended) {
		state.initialise(best, killer_list, inCheck, extended);
		getNextMovesAtPly();
		return this;
	}

	public boolean hasNext() {
		if (next < count) {
			return true;
		} else {
			getNextMovesAtPly();
			return (next < count);
		}
	}

	public Integer next() {
		assert false; // use nextInt()
		return moves[next++];
	}

	@Override
	public void remove() {
	}

	@Override
	public void forEachRemaining(IntConsumer action) {
	}

	@Override
	public int nextInt() {
		if (hasNext()) {
			if (lazyComparator != null) {
				selectBestRemaining();
			}
			return moves[next++];
		} else {
			return Move.NULL_MOVE;
		}
	}

	private void selectBestRemaining() {
		int best = next;
		for (int i = next + 1; i < count; i++) {
			if (lazyComparator.compare(moves[i], moves[best]) < 0) {
				best = i;
			}
		}
		if (best != next) {
			int tmp = moves[best];
			moves[best] = moves[next];
			moves[next] = tmp;
		}
	}
	
	private void set(int[] move_array, int length) {
		moves = move_array;
		count = length;
		next = 0;
		if (pendingComparator != null && !LAZY_SORT) {
			// Diagnostic path: sort the whole list up front (comparators order best-first)
			IntArrays.quickSort(move_array, 0, length, pendingComparator);
			lazyComparator = null;
		} else {
			lazyComparator = pendingComparator;
		}
		pendingComparator = null;
	}
	
	private void set(int move) {
		moves[0] = move;
		count = 1;
		next = 0;
		lazyComparator = null;
		pendingComparator = null;
	}
	
	private void empty() {
		moves[0] = Move.NULL_MOVE;
		count = 0;
		next = 0;
		lazyComparator = null;
		pendingComparator = null;
	}
	
	public void getNextMovesAtPly() {
		state.moves_index = 0;

		switch (state.nextCheckPoint) {
		case 0:
			// Return best Move if valid
			state.nextCheckPoint = 1;
			state.isWhite = pm.onMoveIsWhite();
			if (isBestMoveValid()) {
				state.bestMove = Move.setBest(state.bestMove);
				if (EubosEngineMain.ENABLE_ASSERTS) {
					assert state.isWhite == Piece.isWhite(Move.getOriginPiece(state.bestMove));
				}
				set(state.bestMove);
				break;
			}
			// Note fall-through to next stage if no valid best move
		case 1:
			// Generate pawn promotions
			state.nextCheckPoint = 2;
			getPawnPromotions();
			if (state.moves_index != 0) {
				sortTacticalMoves();
				set(state.moves, state.moves_index);
				break;
			}
			// Note fall-through to next stage if no promotions
		case 2:
			// Generate all captures other than pawn promotions
			state.nextCheckPoint = 3;
			getNonPawnPromotionCaptures();
			if (state.moves_index != 0) {
				sortTacticalMoves();
				set(state.moves, state.moves_index);
				break;
			}
			// Note fall-through to next stage if no captures
		case 3:
			if (state.extendedSearch && (!state.needToEscapeMate || state.legal_move_existed)) {
				// Quiescent search shall terminate here, if the side to move is not in check or a legal move was already searched
				empty();
				break;
			} else if (state.killers == null) {
				doQuiet();
				break;
			} else {
				state.nextCheckPoint = 4;
				if (checkKiller(0)) break;
			}
			// Note fall-through to try next killer
		case 4:
			state.nextCheckPoint = 5;
			if (checkKiller(1)) break;
			// Note fall-through to try next killer
		case 5:
			state.nextCheckPoint = 6;
			if (checkKiller(2)) break;
			// Note fall-through to quiet moves
		case 6:
		case 7:
			// Lastly, generate all quiet moves (i.e. that aren't best, killers, or tactical moves)
			state.nextCheckPoint = 8;
			doQuiet();
			break;
		default:
			empty();
			break;
		}
	}
	
	private void doQuiet() {
		state.nextCheckPoint = 8;
		getQuietMoves();
		if (state.moves_index != 0) {
			set(state.moves, state.moves_index);
			return;
		}
		empty();
	}

	private boolean checkKiller(int killerNum) {
		if (state.killers[killerNum] != Move.NULL_MOVE &&
			!Move.areEqual(state.bestMove, state.killers[killerNum]) && 
			pm.getTheBoard().isPlayableMove(state.killers[killerNum], state.needToEscapeMate, pm.castling)) {
			set(state.killers[killerNum]);
			return true;
		}
		return false;
	}

	private boolean isBestMoveValid() {
		if (state.bestMove != Move.NULL_MOVE) { 
			if ((!state.extendedSearch || isValidBestMoveForExtendedSearch()) &&
				(Move.isBest(state.bestMove) || bestMoveIsPlayable())) {
				return true;
			}
			state.bestMove = Move.NULL_MOVE; // If it wasn't valid, invalidate it
		}
		return false;
	}
	
	private boolean bestMoveIsPlayable() {
		return pm.getTheBoard().isPlayableMove(state.bestMove, state.needToEscapeMate, pm.castling);
	}
	
	private boolean isValidBestMoveForExtendedSearch() {
		return state.extendedSearch && 
			(Move.isQueenPromotion(state.bestMove) || Move.isCapture(state.bestMove));
	}

	private IAddMoves setupQuietMoveAdder() {
		IAddMoves moveAdder = null;
		if (state.killers == null) {
			ma_quietNoKillers.reset();
			moveAdder = ma_quietNoKillers;
		} else {
			ma_quietConsumeKillers.reset();
			moveAdder = ma_quietConsumeKillers;
		}
		return moveAdder;
	}
	
	private void getPawnPromotions() {
		pm.getTheBoard().getPawnPromotionMovesForSide(ma_promotions, state.isWhite);
	}

	private void getNonPawnPromotionCaptures() {
		pm.getTheBoard().getCapturesExcludingPromotions(ma_captures, state.isWhite);
	}
	
	private void getQuietMoves() {
		IAddMoves moveAdder = setupQuietMoveAdder();
		pm.getTheBoard().getRegularPieceMoves(moveAdder, state.isWhite);
		if (!state.needToEscapeMate) {
			// Can't castle out of check and don't care in extended search
			pm.castling.addCastlingMoves(state.isWhite, moveAdder);
		}
		if (!EubosEngineMain.ENABLE_PERFT) {
			sortQuietMoves();
		}
	}

	private void sortQuietMoves() {
		pendingComparator = null;
		if (state.moves_index < 2) return;
		switch (ordering % 3) {
		case 0:
			/* Don't order the move list in this case. */
			break;
		case 1:
			pendingComparator = history.moveHistoryComparator; // selected lazily in nextInt()
			break;
		case 2:
			IntArrays.quickSort(state.moves, 0, state.moves_index, history.moveHistoryComparator);
			IntArrays.reverse(state.moves, 0, state.moves_index);
			break;
		default:
			if (EubosEngineMain.ENABLE_ASSERTS)
				assert false : String.format("Bad move ordering scheme %d!", ordering);
			break;
		}
		
	}
	
	private void sortTacticalMoves() {
		pendingComparator = null;
		if (state.moves_index < 2) return;
		if (ply == 0) {
			// At the root node use different mechanisms for move ordering in different threads
			switch (ordering % 3) {
			case 0:
				/* Don't order the move list in this case. */
				break;
			case 1:
				pendingComparator = Move.mvvLvaComparator; // selected lazily in nextInt()
				break;
			case 2:
				IntArrays.quickSort(state.moves, 0, state.moves_index, Move.mvvLvaComparator);
				IntArrays.reverse(state.moves, 0, state.moves_index);
				break;
			default:
				if (EubosEngineMain.ENABLE_ASSERTS)
					assert false : String.format("Bad move ordering scheme %d!", ordering);
				break;
			}
		} else {
			// At all other nodes use MVV/LVA, selected lazily in nextInt()
			pendingComparator = Move.mvvLvaComparator;
		}
	}	
	
	public class MoveAdderPromotions implements IAddMoves {
		public void addPrio(int move) {
			if (EubosEngineMain.ENABLE_ASSERTS) {
				assert !Piece.isKing(Move.getTargetPiece(move));
			}
			if (Move.areEqual(move, state.bestMove)) {
				// Silently consume
			} else {
				state.moves[state.moves_index++] = move;
			}
			handleUnderPromotions(move);
		}

		public void addNormal(int move) {
		} // Doesn't deal with quiet moves by design

		public boolean isLegalMoveFound() {
			// This is only used by the legal move checker, which is for detecting quiescent positions
			return false;
		}

		@SuppressWarnings("unused")
		protected void handleUnderPromotions(int move) {
			if (EubosEngineMain.ENABLE_PERFT) {
				// Add them in the order they will be sorted into
				int under1 = Move.setPromotion(move, Piece.BISHOP);
				int under2 = Move.setPromotion(move, Piece.KNIGHT);
				int under3 = Move.setPromotion(move, Piece.ROOK);
				state.moves[state.moves_index++] = under1;
				state.moves[state.moves_index++] = under2;
				state.moves[state.moves_index++] = under3;
			} else if (ply == 0 && Move.isQueenPromotion(move)) {
				state.moves[state.moves_index++] = Move.setPromotion(move, Piece.KNIGHT);
			}
		}
	}

	public class MoveAdderCaptures extends MoveAdderPromotions implements IAddMoves {
		@Override
		public void addPrio(int move) {
			if (EubosEngineMain.ENABLE_ASSERTS) {
				assert !Piece.isKing(Move.getTargetPiece(move));
			}
			if (Move.areEqual(move, state.bestMove)) {
				// Silently consume
			} else {
				state.moves[state.moves_index++] = move;
			}
		}
	}

	public class QuietMovesWithNoKillers extends MoveAdderPromotions implements IAddMoves {
		protected boolean legalQuietMoveAdded = false;
		
		@Override
		public void addPrio(int move) {
		} // Doesn't deal with tactical moves by design

		@Override
		public void addNormal(int move) {
			if (Move.areEqual(move, state.bestMove))
				return;
			state.moves[state.moves_index++] = move;
			legalQuietMoveAdded = true;
		}
		
		public void reset() {
			legalQuietMoveAdded = false;
			// Need to set move count correctly when we reset?
		}
		
		@Override
		public boolean isLegalMoveFound() {
			return legalQuietMoveAdded;
		}
	}

	public class QuietMovesConsumingKillers extends QuietMovesWithNoKillers implements IAddMoves {
		@Override
		public void addNormal(int move) {
			if (Move.areEqual(move, state.bestMove))
				return;
			if (KillerList.isMoveOnListAtPly(state.killers, move))
				return;
			state.moves[state.moves_index++] = move;
			legalQuietMoveAdded = true;
		}
	}
}
