package org.prlprg.session.gnur;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.prlprg.TestConfig;
import org.prlprg.session.RSession;
import org.prlprg.session.TestRSession;
import org.prlprg.sexp.EnvSXP;
import org.prlprg.sexp.SEXP;
import org.prlprg.util.Pair;

/// A pool of GNU-R processes, which restarts a process that died.
///
/// Each thread leases a process, which it uses for every evaluation until it [releases][#release()]
/// it, so that an evaluation's callback (see [#eval(String, SEXP, UnaryOperator)]) and the
/// evaluations of one test use the same process. A released process is leased again, so there are
/// about as many processes as threads that evaluate at once.
class RestartingGNURProcess implements GNUR {
  static @Nullable RestartingGNURProcess INSTANCE;
  static @Nullable RestartingGNURProcess RSH_INSTANCE;

  /// Every pool, for [#release()].
  private static final List<RestartingGNURProcess> POOLS = new CopyOnWriteArrayList<>();

  private final TestRSession session;
  private final Duration timeout;
  private final ThreadLocal<@Nullable GNUR> leased = new ThreadLocal<>();
  private final ConcurrentLinkedDeque<GNUR> idle = new ConcurrentLinkedDeque<>();
  private final Set<GNUR> processes = ConcurrentHashMap.newKeySet();

  RestartingGNURProcess(TestRSession session) {
    this(session, Duration.ofSeconds(TestConfig.R_EVAL_TIMEOUT));
  }

  /// `timeout` is how long each evaluation may take before the process is killed.
  RestartingGNURProcess(TestRSession session, Duration timeout) {
    this.session = session;
    this.timeout = timeout;
    POOLS.add(this);
  }

  /// Return the processes the current thread leased to their pools.
  static void release() {
    POOLS.forEach(RestartingGNURProcess::releaseLeased);
  }

  private void releaseLeased() {
    var R = leased.get();
    if (R != null) {
      leased.remove();
      idle.push(R);
    }
  }

  /// The current thread's process, leasing one if it has none, and starting one if none is idle.
  private GNUR process() {
    var R = leased.get();
    if (R != null && R.isAlive()) {
      return R;
    }
    if (R != null) {
      processes.remove(R);
    }

    while ((R = idle.poll()) != null && !R.isAlive()) {
      processes.remove(R);
    }
    if (R == null) {
      R = new SingleGNURProcess(session, timeout);
      processes.add(R);
    }
    leased.set(R);
    return R;
  }

  @Override
  public boolean isAlive() {
    var R = leased.get();
    return R != null && R.isAlive();
  }

  @Override
  public SEXP eval(String source) {
    return process().eval(source);
  }

  @Override
  public SEXP eval(String source, SEXP input) {
    return process().eval(source, input);
  }

  @Override
  public SEXP eval(String source, SEXP input, UnaryOperator<SEXP> callback) {
    return process().eval(source, input, callback);
  }

  @Override
  public Pair<SEXP, String> capturingEval(String source) {
    return process().capturingEval(source);
  }

  @Override
  public EnvSXP evalEnvironment(String source) {
    return process().evalEnvironment(source);
  }

  @Override
  public void close() {
    POOLS.remove(this);
    processes.forEach(GNUR::close);
    processes.clear();
    idle.clear();
  }

  @Override
  public RSession getSession() {
    return session;
  }
}
