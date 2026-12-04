package com.timelessOrbit.gamestate;

/** One row of the lobby "Top 5 winners" list. */
public class LeaderboardEntry {
	private int rank;
	private String username;
	private long wins;
	private long games;
	private long totalBonus;

	public LeaderboardEntry(int rank, String username, long wins, long games, long totalBonus) {
		this.rank = rank;
		this.username = username;
		this.wins = wins;
		this.games = games;
		this.totalBonus = totalBonus;
	}

	public int getRank() {
		return rank;
	}

	public String getUsername() {
		return username;
	}

	public long getWins() {
		return wins;
	}

	public long getGames() {
		return games;
	}

	public long getTotalBonus() {
		return totalBonus;
	}
}
