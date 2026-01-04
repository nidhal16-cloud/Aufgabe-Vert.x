package de.thm.mni.pi2.musicService;

import io.vertx.core.Future;
import io.vertx.core.VerticleBase;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;

import io.vertx.jdbcclient.JDBCPool;
import io.vertx.jdbcclient.JDBCConnectOptions;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.PoolOptions;
import io.vertx.sqlclient.Tuple;

public class MainVerticle extends VerticleBase {

  private Pool pool;

  @Override
  public Future<?> start() {

    Router router = Router.router(vertx);
    router.route().handler(BodyHandler.create());

    //  MariaDB JDBC (Vert.x 5)
    JDBCConnectOptions connectOptions = new JDBCConnectOptions()
      .setJdbcUrl("jdbc:mariadb://localhost:3306/music_service")
      .setUser("root")
      .setPassword("thm123");

    PoolOptions poolOptions = new PoolOptions().setMaxSize(5);
    pool = JDBCPool.pool(vertx, connectOptions, poolOptions);

    //  register USER routes
    router.post("/users").handler(this::handleCreateUser);
    router.get("/users").handler(this::handleGetAllUsers);
    router.get("/users/:id").handler(this::handleGetUserById);
    router.delete("/users/:id").handler(this::handleDeleteUser);

    // register SONG routes
    router.post("/songs").handler(this::handleCreateSong);
    router.post("/users/:userId/songs/:songId").handler(this::handleAssignSongToUser);
    router.get("/users/:userId/songs").handler(this::handleGetSongsOfUser);
    router.delete("/users/:userId/songs/:songId").handler(this::handleRemoveSongFromUser);
    router.delete("/songs/:id").handler(this::handleDeleteSong);
    router.get("/songs").handler(this::handleGetAllSongs);



    //  DB test route
    router.get("/dbtest").handler(ctx -> {
      pool.query("SELECT 1").execute()
        .onSuccess(rows -> ctx.response().end("DB connection OK"))
        .onFailure(err -> ctx.response().setStatusCode(500).end("DB connection failed: " + err.getMessage()));
    });

    router.get("/").handler(ctx ->
      ctx.response().putHeader("content-type", "text/plain").end("MusicService läuft!")
    );

    return vertx.createHttpServer()
      .requestHandler(router)
      .listen(8888)
      .onSuccess(server -> System.out.println("HTTP server started on port 8888"));
  }

  // -------------------------
  // USER HANDLERS 
  // -------------------------

  private void handleCreateUser(RoutingContext ctx) {
    JsonObject body = ctx.body().asJsonObject();
    if (body == null) {
      ctx.response().setStatusCode(400).end("Body must be JSON");
      return;
    }

    String username = body.getString("username");
    String email = body.getString("email");

    if (username == null || username.isBlank() || email == null || email.isBlank()) {
      ctx.response().setStatusCode(400).end("username and email are required");
      return;
    }

    String sql = "INSERT INTO users (username, email) VALUES (?, ?)";
    pool.preparedQuery(sql)
      .execute(Tuple.of(username, email))
      .onSuccess(res -> {
        ctx.response()
          .setStatusCode(201)
          .putHeader("content-type", "application/json")
          .end(new JsonObject()
            .put("message", "User created")
            .put("username", username)
            .put("email", email)
            .encode());
      })
      .onFailure(err -> {
        String msg = err.getMessage() != null ? err.getMessage().toLowerCase() : "";
        if (msg.contains("duplicate") || msg.contains("unique")) {
          ctx.response().setStatusCode(409).end("Email already exists");
        } else {
          ctx.response().setStatusCode(500).end("DB error: " + err.getMessage());
        }
      });
  }

  private void handleGetAllUsers(RoutingContext ctx) {
    pool.query("SELECT id, username, email FROM users")
      .execute()
      .onSuccess(rows -> {
        JsonArray arr = new JsonArray();
        rows.forEach(row -> arr.add(new JsonObject()
          .put("id", row.getInteger("id"))
          .put("username", row.getString("username"))
          .put("email", row.getString("email"))
        ));

        ctx.response()
          .putHeader("content-type", "application/json")
          .end(arr.encode());
      })
      .onFailure(err -> ctx.response().setStatusCode(500).end("DB error: " + err.getMessage()));
  }


  private void handleGetAllSongs(RoutingContext ctx) {
  pool.query("SELECT id, name, genre, created_at FROM songs ORDER BY id")
    .execute()
    .onSuccess(rows -> {
      JsonArray arr = new JsonArray();
      rows.forEach(row -> {
        arr.add(new JsonObject()
          .put("id", row.getInteger("id"))
          .put("name", row.getString("name"))
          .put("genre", row.getString("genre"))
          .put("createdAt", String.valueOf(row.getValue("created_at")))
        );
      });

      ctx.response()
        .putHeader("content-type", "application/json")
        .end(arr.encode());
    })
    .onFailure(err ->
      ctx.response()
        .setStatusCode(500)
        .end("DB error: " + err.getMessage())
    );
}
 

  private void handleGetUserById(RoutingContext ctx) {
    int id;
    try {
      id = Integer.parseInt(ctx.pathParam("id"));
    } catch (Exception e) {
      ctx.response().setStatusCode(400).end("id must be a number");
      return;
    }

    pool.preparedQuery("SELECT id, username, email FROM users WHERE id = ?")
      .execute(Tuple.of(id))
      .onSuccess(rows -> {
        if (!rows.iterator().hasNext()) {
          ctx.response().setStatusCode(404).end("User not found");
          return;
        }
        var row = rows.iterator().next();
        JsonObject user = new JsonObject()
          .put("id", row.getInteger("id"))
          .put("username", row.getString("username"))
          .put("email", row.getString("email"));

        ctx.response()
          .putHeader("content-type", "application/json")
          .end(user.encode());
      })
      .onFailure(err -> ctx.response().setStatusCode(500).end("DB error: " + err.getMessage()));
  }

  private void handleDeleteUser(RoutingContext ctx) {
    int id;
    try {
      id = Integer.parseInt(ctx.pathParam("id"));
    } catch (Exception e) {
      ctx.response().setStatusCode(400).end("id must be a number");
      return;
    }

    // check if user has songs
    pool.preparedQuery("SELECT COUNT(*) AS cnt FROM user_songs WHERE user_id = ?")
      .execute(Tuple.of(id))
      .compose(countRows -> {
        Integer cnt = countRows.iterator().next().getInteger("cnt");
        if (cnt != null && cnt > 0) {
          ctx.response().setStatusCode(409).end("User has songs assigned, cannot delete");
          return Future.failedFuture("stop");
        }
        return pool.preparedQuery("DELETE FROM users WHERE id = ?").execute(Tuple.of(id));
      })
      .onSuccess(res -> {
        if (res.rowCount() == 0) ctx.response().setStatusCode(404).end("User not found");
        else ctx.response().setStatusCode(204).end();
      })
      .onFailure(err -> {
        if ("stop".equals(err.getMessage())) return;
        ctx.response().setStatusCode(500).end("DB error: " + err.getMessage());
      });
  }
  // -------------------------
  // SONG HANDLERS
  // -------------------------
  private void handleCreateSong(RoutingContext ctx) {

    JsonObject body = ctx.body().asJsonObject();
    if (body == null) {

      ctx.response().setStatusCode(400).end("Body must be JSON");
      return;
    }

    String name = body.getString("name");
    String genre = body.getString("genre");
    String createdAt = body.getString("createdAt"); // YYYY-MM-DD

    if (name == null || name.isBlank()) { ctx.response().setStatusCode(400).end("name is required"); return; }
    if (genre == null || genre.isBlank()) { ctx.response().setStatusCode(400).end("genre is required"); return; }
    if (createdAt == null || createdAt.isBlank()) { ctx.response().setStatusCode(400).end("createdAt is required (YYYY-MM-DD)"); return; }

    String sql = "INSERT INTO songs (name, genre, created_at) VALUES (?, ?, ?)";
    pool.preparedQuery(sql)
      .execute(Tuple.of(name, genre, createdAt))
      .onSuccess(res -> {
        ctx.response().setStatusCode(201)
          .putHeader("content-type", "application/json")
          .end(new JsonObject()
            .put("message", "Song created")
            .put("name", name)
            .put("genre", genre)
            .put("createdAt", createdAt)
            .encode());
      })
    .onFailure(err -> ctx.response().setStatusCode(500).end("DB error: " + err.getMessage()));
  }

  private void handleAssignSongToUser(RoutingContext ctx) {
    Integer userId = safeParseInt(ctx.pathParam("userId"));
    Integer songId = safeParseInt(ctx.pathParam("songId"));
    if (userId == null || songId == null) {
      ctx.response().setStatusCode(400).end("userId/songId must be numbers");
      return;
    }

    pool.preparedQuery("SELECT id FROM users WHERE id = ?").execute(Tuple.of(userId))
      .compose(userRows -> {
        if (!userRows.iterator().hasNext()) return Future.failedFuture("USER_NOT_FOUND");
        return pool.preparedQuery("SELECT id FROM songs WHERE id = ?").execute(Tuple.of(songId));
      })
      .compose(songRows -> {
        if (!songRows.iterator().hasNext()) return Future.failedFuture("SONG_NOT_FOUND");
        return pool.preparedQuery("INSERT INTO user_songs (user_id, song_id) VALUES (?, ?)")
          .execute(Tuple.of(userId, songId));
      })
      .onSuccess(res -> ctx.response().setStatusCode(201).end("Song assigned to user"))
      .onFailure(err -> {
        String msg = err.getMessage() == null ? "" : err.getMessage();
        if ("USER_NOT_FOUND".equals(msg)) { ctx.response().setStatusCode(404).end("User not found"); return; }
        if ("SONG_NOT_FOUND".equals(msg)) { ctx.response().setStatusCode(404).end("Song not found"); return; }

        String low = msg.toLowerCase();
        if (low.contains("duplicate") || low.contains("primary")) {
          ctx.response().setStatusCode(409).end("Relation already exists");
        } else {
          ctx.response().setStatusCode(500).end("DB error: " + msg);
        }
      });
  }

  private Integer safeParseInt(String value) {
    try {
      return Integer.parseInt(value);
    } catch (Exception e) {
      return null;
    }
  }

  private void handleGetSongsOfUser(RoutingContext ctx) {
  Integer userId = safeParseInt(ctx.pathParam("userId"));
  if (userId == null) {
    ctx.response().setStatusCode(400).end("userId must be a number");
    return;
  }

  String sql = """
    SELECT s.id, s.name, s.genre, s.created_at
    FROM songs s
    JOIN user_songs us ON us.song_id = s.id
    WHERE us.user_id = ?
    ORDER BY s.id
    """;

  pool.preparedQuery(sql).execute(Tuple.of(userId))
    .onSuccess(rows -> {
      JsonArray arr = new JsonArray();
      rows.forEach(r -> arr.add(new JsonObject()
        .put("id", r.getInteger("id"))
        .put("name", r.getString("name"))
        .put("genre", r.getString("genre"))
        .put("createdAt", String.valueOf(r.getValue("created_at")))
      ));
      ctx.response().putHeader("content-type", "application/json").end(arr.encode());
    })
    .onFailure(err -> ctx.response().setStatusCode(500).end("DB error: " + err.getMessage()));
}



private void handleRemoveSongFromUser(RoutingContext ctx) {
  Integer userId = safeParseInt(ctx.pathParam("userId"));
  Integer songId = safeParseInt(ctx.pathParam("songId"));
  if (userId == null || songId == null) {
    ctx.response().setStatusCode(400).end("userId/songId must be numbers");
    return;
  }

  pool.preparedQuery("DELETE FROM user_songs WHERE user_id = ? AND song_id = ?")
    .execute(Tuple.of(userId, songId))
    .onSuccess(res -> {
      if (res.rowCount() == 0) ctx.response().setStatusCode(404).end("Relation not found");
      else ctx.response().setStatusCode(204).end();
    })
    .onFailure(err -> ctx.response().setStatusCode(500).end("DB error: " + err.getMessage()));
}
private void handleDeleteSong(RoutingContext ctx) {
  Integer id = safeParseInt(ctx.pathParam("id"));
  if (id == null) {
    ctx.response().setStatusCode(400).end("id must be a number");
    return;
  }

  pool.preparedQuery("DELETE FROM songs WHERE id = ?")
    .execute(Tuple.of(id))
    .onSuccess(res -> {
      if (res.rowCount() == 0) ctx.response().setStatusCode(404).end("Song not found");
      else ctx.response().setStatusCode(204).end();
    })
    .onFailure(err -> {
      String msg = err.getMessage() == null ? "" : err.getMessage().toLowerCase();
      if (msg.contains("foreign key") || msg.contains("constraint")) {
        ctx.response().setStatusCode(409).end("Song still assigned to a user");
      } else {
        ctx.response().setStatusCode(500).end("DB error: " + err.getMessage());
      }
    });
}

}


