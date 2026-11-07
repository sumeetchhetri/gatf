/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
package com.gatf.selenium.gatfjdb;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Stack;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.commons.io.FileUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.gatf.selenium.Command;
import com.gatf.selenium.SeleniumTest;
import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.ClassType;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.LocalVariable;
import com.sun.jdi.Location;
import com.sun.jdi.StackFrame;
import com.sun.jdi.VMDisconnectedException;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.ClassPrepareEvent;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.LocatableEvent;
import com.sun.jdi.event.StepEvent;
import com.sun.jdi.event.VMDeathEvent;
import com.sun.jdi.event.VMDisconnectEvent;
import com.sun.jdi.request.BreakpointRequest;
import com.sun.jdi.request.ClassPrepareRequest;

@SuppressWarnings("rawtypes")
public class GatfSelDebugger {

    // session lifecycle at INFO, event/breakpoint/variable chatter at DEBUG (was System.out)
    private static final Logger LOG = LogManager.getLogger(GatfSelDebugger.class);
	private static class DebugState {
		// user breakpoints, as 1-based SEL line numbers (delta-075: was mixing sel/java lines)
		private final Set<Integer> breaks = ConcurrentHashMap.newKeySet();
		private volatile int prevLine;
		private volatile int nextLine;
	}
	
	// Read by the SSE/WebSocket push threads while the JDI event thread + HTTP threads write → concurrent.
	private final Map<String, DebugState> stateMap = new ConcurrentHashMap<>();
	// Implicit breakpoints set to emulate step-over/step-into/initial pause; removed on the next hit so
	// they never linger as invisible user breakpoints.
	private final Set<BreakpointRequest> tempBps = ConcurrentHashMap.newKeySet();
	// Change notification for push channels (delta-075): bumped on every pushed-field mutation.
	private final Object changeLock = new Object();
	private volatile long version = 0;
	private Stack<String> selFiles = new Stack<>();
	private String selscript;
	private String srcCode;
	// 6.0.0: where the debuggee is paused, set by a breakpoint/step event or by Pause, and cleared on every resume. It was
	// the last event, kept after Continue / Step: a Restart sent while the debuggee ran (the UI still showed the old
	// line as paused) asked a running thread for its frames → IncompatibleThreadStateException.
	private volatile Location ploc;
	private volatile com.sun.jdi.ThreadReference pthr;
	private volatile Process proc; // debuggee process (an accept()ed VM has no vm.process())
	private Class debugClass; 
	private VirtualMachine dvm;
	private volatile ClassPrepareEvent cpe;   // Δ145a: set by the event thread, read by UI/test threads
	private Map<String, List<List<Integer[]>>> selToJavaLineMap = null;
	private Thread eventThr = null;
	private volatile int running = 1;
	private volatile AtomicInteger activity = new AtomicInteger(0);
	private volatile String currFile;
	private volatile int state = 0;
	private Command allcmds;
	// Δ163i: the init response shows the first line as paused before the debuggee has reached it (its JVM is still
	// starting). A step / continue sent in that window found no breakpoint event and was dropped ("Please suspend the
	// debugger first"), leaving the session paused on line 1 for good. Commands now wait for the first real pause.
	private volatile boolean pausedOnce = false;
	static final long FIRST_PAUSE_WAIT_MS = 60_000;

	/** Δ163i: wait (bounded) until the debuggee has paused at least once, or the session has ended. */
	boolean awaitFirstPause(long timeoutMs) throws InterruptedException {
		long end = System.currentTimeMillis() + timeoutMs;
		synchronized (changeLock) {
			while (!pausedOnce && running == 1) {
				long w = end - System.currentTimeMillis();
				if (w <= 0) break;
				changeLock.wait(w);
			}
		}
		return pausedOnce;
	}

	private void awaitFirstPause() {
		try {
			awaitFirstPause(FIRST_PAUSE_WAIT_MS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
	
	public boolean isActivityObserved() {
		// delta-075: returned true on both branches → the idle reaper never reaped an abandoned session
		// (closed tab → JDI VM + browser leaked). Checked every 10 s by GatfConfigToolUtil; a session is
		// reaped only after IDLE_CHECKS_BEFORE_REAP consecutive idle checks (~60 s). Any command or push-
		// channel read (connected viewer) counts as activity.
		if(activity.getAndSet(0) > 0) {
			idleChecks = 0;
			return true;
		}
		return ++idleChecks < IDLE_CHECKS_BEFORE_REAP;
	}
	static final int IDLE_CHECKS_BEFORE_REAP = 6;
	private volatile int idleChecks = 0;

	private void changed() {
		synchronized (changeLock) {
			version++;
			changeLock.notifyAll();
		}
	}

	private void setState(int s) {
		state = s;
		changed();
	}

	public long getVersion() {
		return version;
	}

	/** Block until the pushed state changes from {@code seen}, the session ends, or the timeout elapses. */
	public long awaitChange(long seen, long timeoutMs) throws InterruptedException {
		long end = System.currentTimeMillis() + timeoutMs;
		synchronized (changeLock) {
			while (version == seen && running == 1) {
				long w = end - System.currentTimeMillis();
				if (w <= 0) break;
				changeLock.wait(w);
			}
			return version;
		}
	}
	
    public String getSrcCode() {
		return srcCode;
	}

	// Δ163o (bug 9): where the debuggee keeps a (failed) run's trace; the push frames carry its URL once the session ended
	private volatile File traceFile;
	public void setTraceFile(File f) {
		traceFile = f;
	}
	/** Δ163o (sweep): has the debuggee really paused yet? The init response shows line 1 before its JVM got there. */
	public boolean isPausedOnce() {
		return pausedOnce;
	}

	/** The kept trace.zip's console URL after the session ended, else null. */
	public String getTraceUrl() {
		File f = traceFile;
		return running == 0 && f != null && f.isFile() ? com.gatf.selenium.trace.TraceKeep.debugTraceUrl(f) : null;
	}
	
    public String getCurrFile() {
		return currFile;
	}

	public void setSrcCode(String srcCode) {
		this.srcCode = srcCode;
	}

	public String getSelscript() {
		return selscript;
	}

	public void setSelscript(String selscript) {
		this.selscript = selscript;
	}
	
	public Map<String, List<List<Integer[]>>> getDebuggableLines() {
		return selToJavaLineMap;
	}
    
    public int getState() {
    	activity.incrementAndGet();
    	return state;
    }
    
    public boolean getRunning() {
    	activity.incrementAndGet();
    	return running==1;
    }
	
	public int getPrevLine() {
		DebugState ds = currFile == null ? null : stateMap.get(currFile);
		return ds == null ? -1 : ds.prevLine;
	}
	
	public int getNextLine() {
		DebugState ds = currFile == null ? null : stateMap.get(currFile);
		return ds == null ? -1 : ds.nextLine;
	}
	
	private int resolveLines(boolean resolvePrevLine) {
		int nextLine = -1;
		activity.incrementAndGet();
		Location loc = ploc;
		if(loc!=null && loc.toString().indexOf(debugClass.getName()+":")!=-1) {
			boolean found = !resolvePrevLine;
			if(resolvePrevLine) {
				outer: for(String file : selToJavaLineMap.keySet()) {
					for (List<Integer[]> fset : selToJavaLineMap.get(file)) {
						for (Integer[] linf : fset) {
							if(linf[1].equals(loc.lineNumber())) {
								found = true;
								stateMap.get(currFile).prevLine = linf[0];
								break outer;
							}
						}
					}
				}
			}
			if(found) {
				found = false;
				outer: for (List<Integer[]> fset : selToJavaLineMap.get(currFile)) {
					for (Integer[] linf : fset) {
						if(stateMap.get(currFile).prevLine==linf[0]) {
							found = true;
						}
						if(found && stateMap.get(currFile).prevLine<linf[0]) {
							nextLine = linf[0];
							break outer;
						}
					}
				}
			}
		}
		stateMap.get(currFile).nextLine = nextLine;
		changed();
		return nextLine;
	}

	public void connectAndLaunchVM(String[] args) throws Exception {
		activity.incrementAndGet();
    	File dir = new File(FileUtils.getTempDirectory(), "gatf-code/");
    	String cp = System.getProperty("java.class.path") + File.pathSeparatorChar + dir.getAbsolutePath();
    	// public JDI only (delta-078): the old reflective launcher needed --add-opens jdk.jdi on Java 17+
    	GatfJdiLauncher.Launched l = GatfJdiLauncher.launch(cp, debugClass.getName(), args == null ? null : java.util.Arrays.asList(args));
    	dvm = l.vm;
    	proc = l.process;
    }

    public void enableClassPrepareRequest() {
    	activity.incrementAndGet();
        ClassPrepareRequest classPrepareRequest = dvm.eventRequestManager().createClassPrepareRequest();
        classPrepareRequest.addClassFilter(debugClass.getName());
        classPrepareRequest.enable();
    }

    // Δ145a: user breakpoint changes and the ClassPrepare hand-off (cpe + applyPendingBreakpoints) are atomic with
    // respect to each other. Before, an unset landing between "cpe = event" and applyPendingBreakpoints() found no
    // request (returned false) and the pending apply then installed the breakpoint the user had just removed.
    private final Object bpLock = new Object();

    public boolean unsetBreakPoint(int selLineNum) throws AbsentInformationException {
    	synchronized (bpLock) { return unsetBreakPoint0(selLineNum); }
    }

    private boolean unsetBreakPoint0(int selLineNum) throws AbsentInformationException {
    	activity.incrementAndGet();
    	if(!stateMap.get(currFile).breaks.contains(selLineNum)) {
    		return false;
    	}
    	LOG.debug("Removing breakpoint at line {}", selLineNum);
    	int lineNumber = -1;
    	outer: for (List<Integer[]> fset : selToJavaLineMap.get(currFile)) {
			for (Integer[] linf : fset) {
				if(linf[0].equals(selLineNum)) {
					lineNumber = linf[1];
					break outer;
				}
			}
		}
    	if(lineNumber==-1) {
    		return false;
    	}
    	stateMap.get(currFile).breaks.remove(selLineNum);
    	if(cpe==null) {
    		return true; // never applied to the VM (class not prepared yet)
    	}
    	List<BreakpointRequest> bpl = dvm.eventRequestManager().breakpointRequests();
    	for (BreakpointRequest bpr : bpl) {
			if(!tempBps.contains(bpr) && bpr.location().toString().indexOf(debugClass.getName()+":")!=-1 && bpr.location().lineNumber()==lineNumber) {
				dvm.eventRequestManager().deleteEventRequest(bpr);
				return true;
			}
    	}
    	return false;
    }

    public boolean setBreakPoint(int selLineNum) throws AbsentInformationException {
    	synchronized (bpLock) { return setBreakPoint0(selLineNum); }
    }

    private boolean setBreakPoint0(int selLineNum) throws AbsentInformationException {
    	activity.incrementAndGet();
    	if(stateMap.get(currFile).breaks.contains(selLineNum)) {
    		return true;
    	}
    	LOG.debug("Adding breakpoint at line {}", selLineNum);
    	int lineNumber = -1;
    	outer: for (List<Integer[]> fset : selToJavaLineMap.get(currFile)) {
			for (Integer[] linf : fset) {
				if(linf[0].equals(selLineNum)) {
					lineNumber = linf[1];
					break outer;
				}
			}
		}
    	if(lineNumber==-1) {
    		return false;
    	}
    	stateMap.get(currFile).breaks.add(selLineNum);
    	if(cpe==null) {
    		return true; // applied when the class is prepared (see applyPendingBreakpoints)
    	}
    	return createBreakpoint(lineNumber, false);
    }

    private int javaLineFor(String file, int selLineNum) {
    	List<List<Integer[]>> fl = file == null ? null : selToJavaLineMap.get(file);
    	if(fl == null) return -1;
    	for (List<Integer[]> fset : fl) {
			for (Integer[] linf : fset) {
				if(linf[0].equals(selLineNum)) {
					return linf[1];
				}
			}
		}
    	return -1;
    }

    private boolean createBreakpoint(int javaLine, boolean temp) throws AbsentInformationException {
    	if(cpe==null || javaLine<0) return false;
        ClassType classType = (ClassType) cpe.referenceType();
        List<Location> locs = classType.locationsOfLine(javaLine);
        if(locs.isEmpty()) return false;
        BreakpointRequest bpReq = dvm.eventRequestManager().createBreakpointRequest(locs.get(0));
        if(temp) tempBps.add(bpReq);
        bpReq.enable();
        return true;
    }

    // implicit breakpoint at a SEL line of the current file (step emulation / initial pause); skipped
    // when a user breakpoint already covers that line
    private boolean setTempBreakPoint(int selLineNum) throws AbsentInformationException {
    	DebugState ds = stateMap.get(currFile);
    	if(ds!=null && ds.breaks.contains(selLineNum)) return true;
    	return createBreakpoint(javaLineFor(currFile, selLineNum), true);
    }

    private void clearTempBreakpoints() {
    	for (BreakpointRequest r : tempBps) {
    		try { dvm.eventRequestManager().deleteEventRequest(r); } catch (Exception ignore) {}
    	}
    	tempBps.clear();
    }

    // user breakpoints toggled before ClassPrepare
    private void applyPendingBreakpoints() throws AbsentInformationException {
    	for (Map.Entry<String, DebugState> e : stateMap.entrySet()) {
    		for (Integer sl : e.getValue().breaks) {
    			createBreakpoint(javaLineFor(e.getKey(), sl), false);
    		}
    	}
    }

    public void displayVariables(LocatableEvent event) throws IncompatibleThreadStateException, AbsentInformationException {
    	activity.incrementAndGet();
        StackFrame stackFrame = event.thread().frame(0);
        if(stackFrame.location().toString().contains(debugClass.getName())) {
            Map<LocalVariable, Value> visibleVariables = stackFrame.getValues(stackFrame.visibleVariables());
            if (LOG.isDebugEnabled()) {
                LOG.debug("Variables at {} >", stackFrame.location());
                for (Map.Entry<LocalVariable, Value> entry : visibleVariables.entrySet()) {
                    LOG.debug("  {} = {}", entry.getKey().name(), entry.getValue());
                }
            }
        }
    }

    public boolean enableStepIntoRequest(String line) throws AbsentInformationException {
    	activity.incrementAndGet();
    	awaitFirstPause();
        if(pausedInScript()) {
        	Object[] fld = Command.getSubtestFromCall(line, null, null, allcmds);
        	if(fld!=null) {
        		selFiles.push(currFile);
        		resolveLines(true);
        		currFile = fld[5].toString();
        		stateMap.get(currFile).prevLine = (Integer)fld[1];
            	setTempBreakPoint((Integer)fld[1]);
            	resolveLines(false);
            	resumeVm();
        	}
        	setState(-1);
            return true;
        }
    	setState(-1);
    	//StepRequest stepRequest = dvm.eventRequestManager().createStepRequest(cbe.thread(), StepRequest.STEP_LINE, StepRequest.STEP_OVER);
    	//stepRequest.enable();
        return false;
    }

    public boolean enableStepOutRequest() throws AbsentInformationException {
    	activity.incrementAndGet();
    	awaitFirstPause();
        if(pausedInScript() && selFiles.size()>0) {
        	currFile = selFiles.pop();
        	resolveLines(false);
        	setState(-2);
            return true;
        }
    	setState(-2);
        return false;
    }

    public boolean enableStepOverRequest() throws AbsentInformationException {
    	activity.incrementAndGet();
    	awaitFirstPause();
        if(pausedInScript()) {
        	setTempBreakPoint(resolveLines(true));
        	resumeVm();
        	setState(-3);
            return true;
        }
    	setState(-3);
        return false;
    }
    
    public void resume() {
    	activity.incrementAndGet();
    	awaitFirstPause();
    	resumeVm();
    	setState(-4);
    }
    
    /** 6.0.0: Pause stops the debuggee where it is and shows that line, so Step and Restart work from it. */
    public synchronized void suspend() {
    	activity.incrementAndGet();
    	if(pthr == null) {
    		dvm.suspend();
    		if(!locate()) {
    			// not in the script yet (still starting) or already past it: keep it paused anyway; Continue resumes it
    			pthr = null;
    		}
    		try { resolveLines(true); } catch (Exception e) { changed(); }
    	}
    	setState(-5);
    }

    /** True while the debuggee is stopped (breakpoint, step or Pause): Step, Continue and Restart act only then. */
    public boolean isPaused() {
    	return ploc != null || pthr != null;
    }

    private boolean pausedInScript() {
    	Location l = ploc;
    	return l != null && l.toString().indexOf(debugClass.getName()+":") != -1;
    }

    /** Resumes the debuggee; the paused location is cleared first, so the next event's location is never overwritten. */
    private void resumeVm() {
    	ploc = null;
    	pthr = null;
    	dvm.resume();
    	changed();
    }

    /**
     * With the VM suspended, finds the debuggee thread that is running the script and its innermost frame in the test
     * class (a thread in a WebDriver call stops in Selenium code; its caller is the seleasy line).
     */
    private boolean locate() {
    	for (com.sun.jdi.ThreadReference t : dvm.allThreads()) {
    		try {
    			if(!t.isSuspended()) continue;
    			for (StackFrame f : t.frames()) {
    				if(f.location().declaringType().name().equals(debugClass.getName())) {
    					pthr = t;
    					ploc = f.location();
    					return true;
    				}
    			}
    		} catch (IncompatibleThreadStateException | com.sun.jdi.ObjectCollectedException e) {
    			// a thread that started or ended meanwhile
    		}
    	}
    	return false;
    }

    /**
     * Δ163n (bug 5): restart the subtest the debuggee is paused in. Sets {@code SeleniumTest.__restart_target__} to that
     * subtest's method in the (suspended) debuggee and resumes: the next statement start throws a RestartsubtestException
     * for it, every func / hook in between unwinds through its own finally blocks, and that subtest's
     * {@code ___invoke_sub_test_dyn___} replays it; a temp breakpoint pauses the replay on its first statement. Before,
     * the debugger had no restart, and the run-mode flag ({@code ctx.restartSubtest()}) lives in the server JVM.
     * (A first version threw the exception with JDI ThreadReference.stop: asynchronous, and it sets the thread's
     * interrupt flag, so hooks run during the unwind failed with InterruptedException; verifier round.)
     * @return null on success, else the reason
     */
    public synchronized String restartSubtest() {
    	activity.incrementAndGet();
    	awaitFirstPause();
    	if(running != 1) return "The debug session has ended";
    	// 6.0.0: a restart while the debuggee runs stops it first (as Pause does). The current seleasy statement finishes,
    	// then the subtest replays from its first line. Before, it used the last pause's thread, which was running.
    	boolean selfSuspended = false;
    	if(pthr == null) {
    		dvm.suspend();
    		selfSuspended = true;
    		if(!locate()) {
    			resumeVm();
    			return "Not inside a subtest (the script has not reached one, or has finished)";
    		}
    	}
    	boolean resumed = false;
    	try {
    		com.sun.jdi.ThreadReference th = pthr;
    		List<StackFrame> frames = th.frames();
    		List<String> names = new java.util.ArrayList<>();
    		for (StackFrame f : frames) {
    			Location l = f.location();
    			names.add(l.declaringType().name().equals(debugClass.getName()) ? l.method().name() : "");
    		}
    		int idx = RestartPlan.innermostSubtest(names, Command.subtestMethodNames(allcmds));
    		if(idx < 0) {
    			// a manual pause stays paused; a self-pause resumes (finally)
    			return selfSuspended ? "Not inside a subtest (the script is outside every subtest right now)" : "Not paused inside a subtest";
    		}
    		com.sun.jdi.Method m = frames.get(idx).location().method();
    		Map<Integer, Integer> javaToSel = new java.util.HashMap<>();
    		for (List<List<Integer[]>> fl : selToJavaLineMap.values()) {
    			for (List<Integer[]> fset : fl) for (Integer[] linf : fset) javaToSel.putIfAbsent(linf[1], linf[0]);
    		}
    		List<Location> locs = m.allLineLocations();
    		List<Integer> lns = new java.util.ArrayList<>();
    		for (Location l : locs) lns.add(l.lineNumber());
    		int fi = RestartPlan.firstBodyLine(lns, javaToSel);
    		List<com.sun.jdi.ReferenceType> st = dvm.classesByName(SeleniumTest.class.getName());
    		if(st.isEmpty()) return "Restart subtest failed: SeleniumTest is not loaded in the debuggee";
    		ClassType stc = (ClassType) st.get(0);
    		com.sun.jdi.Field target = stc.fieldByName("__restart_target__");
    		if(target == null) return "Restart subtest failed: the debuggee's GATF has no restart support";
    		synchronized (bpLock) {
    			clearTempBreakpoints();
    			if(fi >= 0) {
    				BreakpointRequest bp = dvm.eventRequestManager().createBreakpointRequest(locs.get(fi));
    				tempBps.add(bp);
    				bp.enable();
    			}
    		}
    		stc.setValue(target, dvm.mirrorOf(m.name()));
    		resumeVm();
    		resumed = true;
    		setState(-8);
    		return null;
    	} catch (Exception e) {
    		LOG.warn("Restart subtest failed", e);
    		return "Restart subtest failed: " + e;
    	} finally {
    		if(selfSuspended && !resumed) {
    			try { resumeVm(); } catch (Exception ignore) { }
    		}
    	}
    }
    
    public void destroy() {
    	// delta-075: bounded — was an unbounded wait (runs under the handler's execution lock) and threw
    	// VMDisconnectedException when the VM had already gone
    	try {
    		// Δ163g: end the debuggee with a normal termination (SIGTERM) so its shutdown hook quits its WebDriver sessions
    		// (SeleniumTest.main); dvm.exit() halts it at once and leaked every Grid / cloud session until the Grid's idle timeout.
    		// Breakpoints go first and every thread is resumed, so the hook is not left waiting on a suspended thread.
    		Process pr = proc;
    		if(pr!=null && pr.isAlive()) {
    			try { dvm.eventRequestManager().deleteAllBreakpoints(); } catch (Exception ignore) { }
    			try {
    				// the VM-wide suspend count also suspends threads started later (the shutdown hook's own thread), so
    				// resume the VM until no thread is suspended, then any per-thread counts
    				for (int i = 0; i < 32 && anySuspended(); i++) dvm.resume();
    				for (com.sun.jdi.ThreadReference t : dvm.allThreads()) {
    					while (t.suspendCount() > 0) t.resume();
    				}
    			} catch (Exception ignore) { }
    			pr.destroy();
    			if(!pr.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) dvm.exit(0);
    		} else {
    			dvm.exit(0);
    		}
    	} catch (VMDisconnectedException alreadyGone) {
    	} catch (InterruptedException ie) {
    		Thread.currentThread().interrupt();
    	}
    	long end = System.currentTimeMillis() + 10000;
    	try {
    		while(running==1 && System.currentTimeMillis() < end) {
    			awaitChange(version, 500);
    		}
    	} catch (InterruptedException e) {
    		Thread.currentThread().interrupt();
    	}
    	setState(-6);
    }

    private boolean anySuspended() {
    	for (com.sun.jdi.ThreadReference t : dvm.allThreads()) if (t.suspendCount() > 0) return true;
    	return false;
    }

    // paused at a breakpoint/step: temp breakpoints are spent; resolve the paused SEL line and push it
    private void onPaused() {
    	clearTempBreakpoints();
    	try {
    		resolveLines(true);
    	} catch (Exception e) {
    		changed();
    	}
    	pausedOnce = true;   // after the lines resolve, so a waiting command sees the paused location
    	changed();
    }

    public static GatfSelDebugger debugSession(Class<? extends SeleniumTest> testClass, String[] args, Map<String, List<List<Integer[]>>> selToJavaLineMap, Command out) throws Exception {
        GatfSelDebugger dbgIns = new GatfSelDebugger();
        dbgIns.debugClass = testClass;
        dbgIns.selToJavaLineMap = selToJavaLineMap;
        dbgIns.allcmds = out;
        
    	dbgIns.connectAndLaunchVM(args);
        dbgIns.enableClassPrepareRequest();
        dbgIns.running = 1;
        
        for(String file : selToJavaLineMap.keySet()) {
        	dbgIns.stateMap.put(file, new DebugState());
        }
        dbgIns.currFile = selToJavaLineMap.keySet().iterator().next();
        
		outer: for (List<Integer[]> fset : selToJavaLineMap.get(dbgIns.currFile)) {
			for (Integer[] linf : fset) {
				if(linf[2].equals(2)) {
					dbgIns.stateMap.get(dbgIns.currFile).prevLine = linf[0];
					break outer;
				}
			}
		}
        
        dbgIns.eventThr = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					dbgIns.dvm.resume();
					EventSet eventSet = null;
		            while ((eventSet = dbgIns.dvm.eventQueue().remove()) != null) {
		                for (Event event : eventSet) {
		                    if (event instanceof ClassPrepareEvent) {
		                    	LOG.debug("ClassPrepareEvent received");
		                    	synchronized (dbgIns.bpLock) {
		                    		dbgIns.cpe = (ClassPrepareEvent)event;
		                    		dbgIns.applyPendingBreakpoints();
		                    		dbgIns.setTempBreakPoint(dbgIns.stateMap.get(dbgIns.currFile).prevLine);
		                    	}
		                    	dbgIns.dvm.resume();
		                    } else if (event instanceof BreakpointEvent) {
		                    	LOG.debug("BreakpointEvent received");
		                    	dbgIns.pthr = ((BreakpointEvent) event).thread();
		                    	dbgIns.ploc = ((BreakpointEvent) event).location();
		                    	dbgIns.onPaused();
		                    } else if (event instanceof StepEvent) {
		                    	LOG.debug("StepEvent received");
		                    	dbgIns.pthr = ((StepEvent) event).thread();
		                    	dbgIns.ploc = ((StepEvent) event).location();
		                    	dbgIns.onPaused();
		                    } else {
		                    	dbgIns.ploc = null;
		                    	dbgIns.pthr = null;
		                    	LOG.debug("{} received", event.getClass().getSimpleName());
		                    	if(event instanceof VMDeathEvent) {
		                    		dbgIns.dvm.resume();
		                    	} else if(event instanceof VMDisconnectEvent) {
		                    		break;
		                    	} else {
		                    		dbgIns.dvm.resume();
		                    	}
		                    }
		                }
		            }
				} catch (VMDisconnectedException e) {
		            LOG.info("Debug session ended (debuggee JVM disconnected)");
		        } catch (InterruptedException e) {
		        	LOG.info("Stopping debug session");
		        } catch (Exception e) {
		            LOG.error("Debugger event loop failed", e);
		        } finally {
		        	dbgIns.eventThr = null;
		        	dbgIns.running = 0;
		        	dbgIns.changed();
		        	// debuggee output is inherited (streams live to GATF's console); just make sure the
		        	// process is gone once the VM disconnects
		        	Process pr = dbgIns.proc;
		        	if(pr!=null) {
		        		try {
		        			if(!pr.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) pr.destroyForcibly();
		        		} catch (InterruptedException ie) {
		        			pr.destroyForcibly();
		        			Thread.currentThread().interrupt();
		        		}
		        	}
		        }
			}
		});
        dbgIns.eventThr.start();
        LOG.info("Started debug session");
        return dbgIns;
    }
}
