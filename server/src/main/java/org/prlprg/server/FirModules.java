package org.prlprg.server;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.jetbrains.annotations.UnmodifiableView;
import org.jspecify.annotations.Nullable;
import org.prlprg.fir2c.Fir2CSession;

/// The FIŘ modules whose compiled code clients run, by the client and the id their stubs name them
/// with, so that when a stub asks for its version ([CompileService#compileFirVersion]), the server
/// finds the module and what the client already has of it (see `server/doc/lazy-versions.md`).
///
/// A module is the client's own: other clients have their own sessions, even of the same module. A
/// module registered for the anonymous client `""` is visible to every client: only the test
/// harness registers such modules ([#freshId]).
public final class FirModules {
  /// A registered module.
  ///
  /// @param ccOpt The C optimization level its code is compiled with.
  /// @param versionStats Whether its code is compiled with `-DFIR_VERSION_STATS` (it counts the
  ///     calls of each version, see `Fir_stats_versions_get` in `client/rsh/src/fir2c/runtime.h`).
  public record Entry(Fir2CSession session, int ccOpt, boolean versionStats) {}

  /// A module's client and id.
  public record Key(String client, String id) {}

  private final Map<Key, Entry> entries = new ConcurrentHashMap<>();

  /// The ids that were given to modules, registered or not (yet), which [#claimId] never gives
  /// again unless [#release]d. [#remove] keeps them, since the client may still have the module's
  /// code.
  private final Set<Key> claimed = ConcurrentHashMap.newKeySet();

  private final AtomicInteger nextId = new AtomicInteger(1);

  /// An id no module was registered with before, for a new [Fir2CSession].
  ///
  /// Ids must never repeat: they prefix the module's C names, and a client's JIT remembers where
  /// it found a name for as long as it runs.
  public String freshId() {
    return "m" + nextId.getAndIncrement();
  }

  /// An id for a new module of `client`: `base`, or if the client has it already, `base` with a
  /// counter suffix. `base` must not be a [#freshId()].
  public String claimId(String client, String base) {
    for (var i = 0; ; i++) {
      var id = i == 0 ? base : base + "_" + i;
      if (claimed.add(new Key(client, id))) {
        return id;
      }
    }
  }

  /// Mark `ids` as claimed for `client`, which has them already.
  public void claim(String client, Collection<String> ids) {
    ids.forEach(id -> claimed.add(new Key(client, id)));
  }

  /// Make `id` claimable again for `client`, which got no code for it (its compile failed).
  public void release(String client, String id) {
    claimed.remove(new Key(client, id));
  }

  /// Register `session`'s module for `client` under its id, replacing whatever was registered
  /// under it.
  public void register(String client, Fir2CSession session, int ccOpt, boolean versionStats) {
    entries.put(new Key(client, session.id()), new Entry(session, ccOpt, versionStats));
  }

  /// The module `client` registered as `id`, else the one registered as `id` for every client.
  public @Nullable Entry get(String client, String id) {
    var entry = entries.get(new Key(client, id));
    return entry != null ? entry : entries.get(new Key("", id));
  }

  public void remove(String client, String id) {
    entries.remove(new Key(client, id));
  }

  /// The registered modules.
  public @UnmodifiableView Set<Key> keys() {
    return Collections.unmodifiableSet(entries.keySet());
  }
}
