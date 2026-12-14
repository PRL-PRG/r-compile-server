package org.prlprg.session;

/// A package's namespace failed to load (see [GNURSession#loadPackage]).
public final class PackageLoadException extends RuntimeException {
  public PackageLoadException(String name, String version, Throwable cause) {
    super("Failed to load package " + name + " " + version, cause);
  }
}
