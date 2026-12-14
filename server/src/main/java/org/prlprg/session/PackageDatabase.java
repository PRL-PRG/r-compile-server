package org.prlprg.session;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.*;
import java.util.logging.Logger;
import java.util.zip.InflaterInputStream;
import org.prlprg.rds.RDSException;
import org.prlprg.rds.RDSReader;
import org.prlprg.sexp.*;

/**
 * Read a package database. As described in the <a
 * href="https://cran.r-project.org/doc/manuals/r-devel/R-ints.html#SEXPTYPEs">Lazy Loading</a>
 * section of the R internals manual, the package database is located in the R subdirectory of the
 * installed package and consists of two files: a compressed index file with the extension .rdx and
 * a serialized object file with the extension .rdb.
 *
 * <p>This class can load object in the package on demand, and not all of them at once.
 */
public class PackageDatabase {
  private static Logger LOGGER = Logger.getLogger(PackageDatabase.class.getName());
  private final RandomAccessFile objectFile;
  private final HashMap<String, IntSXP> index = new HashMap<>();
  private final HashMap<String, IntSXP> tmpEnvs = new HashMap<>();
  private final HashMap<String, SEXP> objects = new HashMap<>();
  private final RSession session;
  private final EnvHook envHook = new EnvHook();
  /// The environments of `tmpEnvs` by name. An environment is added before its content is read,
  /// so a reference to it from its own content (a cycle) gets the same object.
  private final HashMap<String, UserEnvSXP> envs = new HashMap<>();
  /// The names of `envs` in the order they were added.
  private final List<String> envOrder = new ArrayList<>();

  private class EnvHook implements RDSReader.Hook {
    @Override
    public SEXP hook(SEXP sexp) throws IOException {
      if (!(sexp instanceof StrSXP s) || !tmpEnvs.containsKey(s.get(0))) {
        return sexp;
      }
      var name = s.get(0);
      var env = envs.get(name);
      if (env != null) {
        return env;
      }
      env = new UserEnvSXP();
      var start = envOrder.size();
      envs.put(name, env);
      envOrder.add(name);
      try {
        // An environment other than a special one (global, namespace, base...) is serialized as a
        // list (see `makeLazyLoadDB`).
        if (!(readObject(name, tmpEnvs) instanceof VecSXP v)) {
          throw new IOException("Persistent environment " + name + " isn't serialized as a list");
        }
        fillEnv(env, v);
      } catch (Throwable e) {
        // A later reference must read it again, not get the unfilled environment. So must one to
        // an environment read during this read, which may refer to it.
        var dropped = envOrder.subList(start, envOrder.size());
        dropped.forEach(
            n -> {
              envs.remove(n);
              objects.remove(n);
            });
        dropped.clear();
        throw e;
      }
      return env;
    }
  }

  /// Set `env`'s parent and bindings to those of `v`, the list that an environment other than a
  /// special one is serialized as, with the elements `bindings` and `enclos`.
  ///
  /// See `makeLazyLoadDB` in GNU-R's `src/library/tools/R/makeLazyLoad.R`.
  private static void fillEnv(UserEnvSXP env, VecSXP v) {
    var names = (StrSXP) v.attributes().get("names");
    assert Objects.requireNonNull(names).get(0).equals("bindings");
    assert names.get(1).equals("enclos");

    var symbols = (VecSXP) v.get(0);
    names = (StrSXP) symbols.attributes().get("names");
    assert names != null;
    var bindings = new LinkedHashMap<String, SEXP>();
    for (int i = 0; i < symbols.size(); i++) {
      var name = names.get(i);
      assert name != null;
      bindings.put(name, symbols.get(i));
    }

    env.setParent((EnvSXP) v.get(1));
    env.setBindings(bindings);
  }

  /**
   * Create a new package database.
   *
   * @param pkgDir The path to the library where the package is installed.
   * @param packageName The name of the package.
   */
  public PackageDatabase(RSession session, Path pkgDir, String packageName) throws IOException {
    this.session = session;
    // .libPaths and installed_packages() in R can help to see
    // where packages are installed
    var basePath = pkgDir.resolve(packageName + "/R");
    // Read the index file .rdx
    // we get a list with 3 elements, variables, references and compressed
    // See LazyLoading in https://cran.r-project.org/doc/manuals/r-devel/R-ints.html
    var indexFile = RDSReader.readFile(session, basePath.resolve(packageName + ".rdx").toFile());

    // Load objects .rdb
    objectFile = new RandomAccessFile(String.valueOf(basePath.resolve(packageName + ".rdb")), "r");

    // Read the index
    if (indexFile instanceof VecSXP l) {
      var variables = (VecSXP) l.get(0);
      var references = (VecSXP) l.get(1);
      var compressed = l.get(2);
      if (compressed instanceof IntSXP i) {
        var algo =
            switch (i.get(0)) {
              case 2 -> "bzip2";
              case 3 -> "xz";
              default -> "unknown";
            };
        // For the other ones, there would be one more byte in addition to the length
        // that would contain the compression method again or 0 if the compressed size
        // had exceeded the uncompressed one.
        throw new RuntimeException(algo + " compression detected; only zlib is supported");
      }

      populateIndex(variables, index);
      populateIndex(references, tmpEnvs);
    } else {
      throw new IllegalArgumentException("Invalid index file");
    }
  }

  private static void populateIndex(VecSXP offsets, HashMap<String, IntSXP> offsetMap) {
    var names = offsets.names();
    for (int i = 0; i < offsets.size(); i++) {
      var posInRdb = (IntSXP) offsets.get(i);
      offsetMap.put(names.get(i), posInRdb);
    }
  }

  /**
   * Get the names of the symbols in the package database. It corresponds to the `variables` field
   * in the index file (.rdb)
   *
   * @return
   */
  public Set<String> getSymbolNames() {
    return index.keySet();
  }

  /**
   * Get the object with the given name. This will look at the cache or read the rdb file and use
   * the offset and length information from the index file to read the object.
   *
   * @param name
   * @return
   */
  public SEXP getObject(String name) throws IOException {
    return readObject(name, index);
  }

  private SEXP readObject(String name, HashMap<String, IntSXP> offsets) throws IOException {
    var obj = objects.get(name);
    if (obj != null) {
      return obj;
    }

    var posInRdb = offsets.get(name);
    objectFile.seek(posInRdb.get(0));
    byte[] raw = new byte[posInRdb.get(1)];
    objectFile.readFully(raw);
    // The first 4 bytes are the uncompressed size for the chunk we read
    // It is a big endian int
    int length = (raw[0] << 24) | (raw[1] << 16) | (raw[2] << 8) | raw[3];
    // assert length >= raw.length - 4;

    var input = new ByteArrayInputStream(raw);
    input.skipNBytes(4);
    obj = RDSReader.readStream(session, new InflaterInputStream(input), envHook);

    objects.put(name, obj);
    return obj;
  }

  /**
   * Get all the objects in the package database.
   *
   * @return
   */
  public HashMap<String, SEXP> getBindings() throws IOException {
    if (objects.size() == index.size() + tmpEnvs.size()) {
      return objects;
    }
    if (index.containsKey(".__NAMESPACE__.")) {
      readObject(".__NAMESPACE__.", index);
    }

    // Problems:
    // - .doSortWrap : cycle in with env:4
    // - globalCallingHandlers : same as .doSortWrap
    // - conflictRules : same
    // - .doWrap : same (but it seems it depends on the order of the symbol reading
    // - .dynLibs: cycle with env:4
    // - .libPaths: same
    for (var name : index.keySet()) {
      // LOGGER.info("Loading " + name);

      // An object that refers to a package that fails to load isn't bound. The failed package
      // isn't registered, so a later request tries it again.
      try {
        readObject(name, index);
      } catch (RDSException | PackageLoadException e) {
        LOGGER.warning("Error loading " + name + ": " + e.getMessage());
      }
    }

    var notClos =
        objects.entrySet().stream()
            .filter(e -> !(e.getValue() instanceof CloSXP))
            .map(e -> e.getKey() + ":" + e.getValue().type())
            .toList();
    LOGGER.info("Not Closures: " + notClos);

    // Remove the persist environments
    objects.keySet().removeAll(tmpEnvs.keySet());

    return objects;
  }
}
