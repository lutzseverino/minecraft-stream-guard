package fr.xephi.authme.api.v3;

import org.bukkit.entity.Player;

public final class AuthMeApi {
  private static final AuthMeApi INSTANCE = new AuthMeApi();

  public static AuthMeApi getInstance() {
    return INSTANCE;
  }

  public Player authenticated;

  public boolean isAuthenticated(Player player) {
    return authenticated == player;
  }
}
