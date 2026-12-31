package eubos.main;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedWriter;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Scanner;

import eubos.search.Score;

public abstract class AbstractEubosIntegration {
	protected EubosEngineMain classUnderTest;
	protected Thread eubosThread;
	
	protected ArrayList<CommandPair> commands = new ArrayList<CommandPair>();
	
	// Test infrastructure to allow pushing commands into Eubos and sniffing them out.
	protected PipedWriter inputToEngine;
	protected final ByteArrayOutputStream testOutput = new ByteArrayOutputStream();
	
	// Command building blocks
	protected static final String CMD_TERMINATOR = System.lineSeparator();
	protected static final String POS_FEN_PREFIX = "position fen ";
	protected static final String POS_START_PREFIX = "position startpos ";
	protected static final String GO_DEPTH_PREFIX = "go depth ";
	protected static final String GO_WTIME_PREFIX = "go wtime ";
	protected static final String GO_BTIME_PREFIX = "go btime ";
	protected static final String GO_TIME_PREFIX = "go movetime ";
	protected static final String BEST_PREFIX = "bestmove ";
	
	// Whole Commands
	// Inputs
	protected static final String UCI_CMD = "uci"+CMD_TERMINATOR;
	protected static final String ISREADY_CMD = "isready"+CMD_TERMINATOR;
	protected static final String NEWGAME_CMD = "ucinewgame"+CMD_TERMINATOR;
	protected static final String GO_INF_CMD = "go infinite"+CMD_TERMINATOR;
	protected static final String STOP_CMD = "stop"+CMD_TERMINATOR;
	protected static final String QUIT_CMD = "quit"+CMD_TERMINATOR;
	// Outputs
	protected static final String ID_NAME_CMD = String.format("id name Eubos %d.%d%s", 
			EubosEngineMain.EUBOS_MAJOR_VERSION, EubosEngineMain.EUBOS_MINOR_VERSION, CMD_TERMINATOR);
	protected static final String ID_AUTHOR_CMD = "id author Chris Bolt"+CMD_TERMINATOR;
	protected static final String OPTION_HASH = "option name Hash type spin default 256 min 4 max 4000"+CMD_TERMINATOR;
	protected static final String OPTION_MOVE_OVERHEAD = "option name Move Overhead type spin default 10 min 0 max 5000"+CMD_TERMINATOR;
	protected static final String OPTION_GENERATE_TRAINING_DATA = "option name Generate Training Data type check default false"+CMD_TERMINATOR;
	protected static final String OPTION_RANDOM_MOVE = "option name Random Move type check default false"+CMD_TERMINATOR;
	protected static final String OPTION_THREADS = String.format(
			"option name Threads type spin default 1 min 1 max %s%s",
			Runtime.getRuntime().availableProcessors(), CMD_TERMINATOR);
	protected static final String UCI_OK_CMD = "uciok"+CMD_TERMINATOR;
	protected static final String READY_OK_CMD = "readyok"+CMD_TERMINATOR;
	
	protected static final int sleep_50ms = 50;
	protected boolean failed = false;

	protected void setupEngine() {
		failed = false;
		commands.add(new CommandPair(UCI_CMD, ID_NAME_CMD+ID_AUTHOR_CMD+OPTION_HASH+OPTION_THREADS+OPTION_MOVE_OVERHEAD+
				                              OPTION_GENERATE_TRAINING_DATA+OPTION_RANDOM_MOVE+UCI_OK_CMD));
		commands.add(new CommandPair("setoption name NumberOfWorkerThreads value 1"+CMD_TERMINATOR, null));
		commands.add(new CommandPair("setoption name Hash value 256"+CMD_TERMINATOR, null));
		commands.add(new CommandPair(ISREADY_CMD,READY_OK_CMD));
		commands.add(new CommandPair(NEWGAME_CMD,null));
		commands.add(new CommandPair(ISREADY_CMD,READY_OK_CMD));
	}
	
	protected void startupEngine(String threadName) throws IOException {
		System.setOut(new PrintStream(testOutput));
		inputToEngine = new PipedWriter();
		classUnderTest = new EubosEngineMain(inputToEngine);
		eubosThread = new Thread(classUnderTest);
		eubosThread.setName(threadName);
		eubosThread.start();
	}
	
	protected void shutdownEngine() throws IOException, InterruptedException {
		if (eubosThread.isAlive()) {
			inputToEngine.write(QUIT_CMD);
			inputToEngine.flush();
		}
		classUnderTest = null;
		eubosThread = null;
	}
	
	protected String parseReceivedCommandString(String recievedCmd, boolean checkInfoMessages) {
		String parsedCmd = "";
		String currLine = "";
		Scanner scan = new Scanner(recievedCmd);
		while (scan.hasNextLine()) {
			currLine = scan.nextLine();
			if (currLine.startsWith("#")) {
				/* Silently consume JOL warnings like:
				 * # WARNING: Unable to get Instrumentation. Dynamic Attach failed. You may add this JAR as -javaagent manually, or supply -Djdk.attach.allowAttachSelf
				 * # WARNING: Unable to attach Serviceability Agent. Unable to attach even with module exceptions: [org.openjdk.jol.vm.sa.SASupportException: Sense failed., org.openjdk.jol.vm.sa.SASupportException: Sense failed., org.openjdk.jol.vm.sa.SASupportException: Sense failed.]
				 */
			} else if (!currLine.contains("info")) {
				//EubosEngineMain.logger.info(String.format("raw text received was '%s'", currLine));
				parsedCmd += (currLine + CMD_TERMINATOR);
			} else if (checkInfoMessages) {
				// parse to remove time from info messages
				parsedCmd += (removeTimeFieldsFromUciInfoMessage(currLine) + CMD_TERMINATOR);
			} else {
				// omit line
			}
		}
		scan.close();
		return parsedCmd;
	}
	
	int lastScore = 0;
	// Most recent "info ... score ..." line seen from the engine, used to check the final reported score
	private String lastScoreLine = null;
	
	private static final int MONITOR_TIMEOUT_MS = 60000;
	
	protected String removeTimeFieldsFromUciInfoMessage(String info) {
		String [] array = info.split(" ");
		StringBuilder output = new StringBuilder();
		boolean delete_next_token = false;
		boolean parse_next_token = false;
		for (String token : array) {
			if (delete_next_token) {
				// Validate the value is numeric, then skip it
				Integer.parseInt(token);
				delete_next_token = false;
				continue;
			}
			if (parse_next_token) {
				lastScore = Integer.parseInt(token);
				parse_next_token = false;
			}
			output.append(' ').append(token);
			if (token.equals("nps") || token.equals("time")) {
				delete_next_token = true;
			} else if (token.equals("cp")) {
				parse_next_token = true;
			}
		}
		return output.toString().trim();
	}
	
	private void filterEngineOutput(String parsedCmd, String filter)
	{
		parsedCmd.lines().filter(l -> l.contains(filter)).forEach(System.err::println);
	}
	
	protected boolean performTest(int timeout) throws IOException, InterruptedException {
		return performTest(timeout, false);
	}

	protected boolean performTest(int timeout, boolean checkInfoMsgs) throws IOException, InterruptedException {
		return performTestHelper(timeout, checkInfoMsgs, 0L, 0);
	}
	
	protected boolean performTestExpectMate(int timeout, int mateInX) throws IOException, InterruptedException {
		return performTestHelper(timeout, true, 0L, mateInX);
	}
	
	protected boolean pokeHashEntryAndPerformTest(int timeout, long hashEntry) throws IOException, InterruptedException {
		return performTestHelper(timeout, false, hashEntry, 0);
	}
	
	protected boolean performTestHelper(int timeout, boolean checkInfoMsgs, long hashEntry, int mateInX) throws IOException, InterruptedException {
		lastScoreLine = null;
		runCommands(timeout, checkInfoMsgs, hashEntry, false);
		if (mateInX != 0) {
			// The final score reported by the engine must be the expected mate, not just some earlier iteration
			String expectation = String.format("mate %d ", mateInX);
			if (lastScoreLine == null || !(lastScoreLine + " ").contains(expectation)) {
				System.err.println(String.format("final score line '%s' does not report '%s'", lastScoreLine, expectation.trim()));
				failed = true;
			}
		}
		return !failed;
	}
	
	public boolean trainingDataMonitor(int expectedScore) throws IOException, InterruptedException {
		if (Score.isMate((short)expectedScore)) return true;
		lastScore = 0;
		runCommands(MONITOR_TIMEOUT_MS, true, 0L, true);
		if (lastScore != expectedScore) {
			System.err.println(lastScore + " is not " + expectedScore);
			failed = true;
		}
		return !failed;
	}
	
	/**
	 * Sends each queued command to the engine and waits for any expected output.
	 * @param monitorMode if true, a "bestmove" line also satisfies the wait (even if unexpected), output isn't echoed,
	 *                    and the settling delay follows the command rather than preceding it
	 */
	private void runCommands(int timeout, boolean checkInfoMsgs, long hashEntry, boolean monitorMode)
			throws IOException, InterruptedException {
		testOutput.flush();
		inputToEngine.flush();
		int commandNumber = 1;
		for (CommandPair currCmdPair : commands) {
			String inputCmd = currCmdPair.getIn();
			if (inputCmd != null) {
				sendCommand(inputCmd, hashEntry, monitorMode);
			}
			if (currCmdPair.expectOutput()) {
				if (!awaitExpectedOutput(currCmdPair, timeout, checkInfoMsgs, monitorMode)) {
					failed = true;
					System.err.println(inputCmd + currCmdPair.getOut() + "command that failed " + (commandNumber-3));
				}
				commandNumber++;
			} else {
				Thread.sleep(sleep_50ms);
			}
		}
	}
	
	private void sendCommand(String inputCmd, long hashEntry, boolean monitorMode) throws IOException, InterruptedException {
		boolean needsSettling = inputCmd.startsWith("position") || inputCmd.startsWith("go");
		if (needsSettling && !monitorMode) {
			Thread.sleep(sleep_50ms);
			// Seed hash table with problematic hash
			if (classUnderTest.rootPosition != null && hashEntry != 0L) {
				classUnderTest.hashMap.putTransposition(classUnderTest.rootPosition.getHash(), hashEntry);
			}
		}
		inputToEngine.write(inputCmd);
		inputToEngine.flush();
		if (needsSettling && monitorMode) {
			Thread.sleep(sleep_50ms);
		}
	}
	
	private boolean awaitExpectedOutput(CommandPair cmdPair, int timeout, boolean checkInfoMsgs, boolean monitorMode)
			throws IOException, InterruptedException {
		boolean received = false;
		int timer = 0;
		while (!received && timer < timeout) {
			// Give the engine thread some CPU time
			Thread.sleep(sleep_50ms);
			timer += sleep_50ms;
			testOutput.flush();
			String chunk = testOutput.toString();
			if (chunk.isEmpty()) continue;
			testOutput.reset();
			String parsedCmd = parseReceivedCommandString(chunk, checkInfoMsgs);
			if (parsedCmd.isBlank()) continue;
			// Only the newly received output is echoed
			if (!monitorMode) {
				System.err.println(parsedCmd);
			}
			parsedCmd.lines().filter(l -> l.contains(" score ")).forEach(l -> lastScoreLine = l);
			if (cmdPair.isExpectedOutput(parsedCmd)) {
				received = true;
				if (!monitorMode) {
					filterEngineOutput(parsedCmd, "mate");
					filterEngineOutput(parsedCmd, "bestmove");
				}
			} else if (monitorMode && parsedCmd.contains(BEST_PREFIX)) {
				// Don't keep waiting if the engine has already finished searching
				received = true;
			}
		}
		return received;
	}
}
