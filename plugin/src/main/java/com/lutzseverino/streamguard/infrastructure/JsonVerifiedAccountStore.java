package com.lutzseverino.streamguard.infrastructure;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import com.lutzseverino.streamguard.application.VerifiedAccountStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;

public final class JsonVerifiedAccountStore implements VerifiedAccountStore {
  private static final Gson JSON =
      new GsonBuilder()
          .setStrictness(Strictness.STRICT)
          .registerTypeAdapter(
              Instant.class,
              new TypeAdapter<Instant>() {
                @Override
                public void write(JsonWriter out, Instant value) throws IOException {
                  out.value(value.toString());
                }

                @Override
                public Instant read(JsonReader in) throws IOException {
                  return Instant.parse(in.nextString());
                }
              })
          .setPrettyPrinting()
          .create();
  private final Path file;

  public JsonVerifiedAccountStore(Path directory) {
    file = directory.resolve("verified-accounts.json");
  }

  @Override
  public Snapshot load() throws IOException {
    if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
      return Snapshot.empty();
    }
    try {
      Snapshot data = JSON.fromJson(Files.readString(file), Snapshot.class);
      if (data == null) {
        throw new IOException("Empty account ledger");
      }
      return data;
    } catch (RuntimeException invalid) {
      throw new IOException("Invalid account ledger", invalid);
    }
  }

  @Override
  public void save(Snapshot snapshot) throws IOException {
    Path directory = file.toAbsolutePath().getParent();
    Files.createDirectories(directory);
    Path temporary = Files.createTempFile(directory, "verified-accounts-", ".tmp");
    try {
      Files.writeString(temporary, JSON.toJson(snapshot));
      Files.move(
          temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (IOException | RuntimeException failure) {
      try {
        Files.deleteIfExists(temporary);
      } catch (IOException cleanup) {
        failure.addSuppressed(cleanup);
      }
      throw failure;
    }
  }
}
