package com.timelessOrbit.controller;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.timelessOrbit.gamestate.LeaderboardEntry;
import com.timelessOrbit.gamestate.PlayerScore;
import com.timelessOrbit.repository.PlayerScoreRepository;

@RestController
@RequestMapping("/api/leaderboard")
@CrossOrigin(origins = { "http://localhost:4200", "http://localhost:8100" })
public class LeaderboardController {

	@Autowired
	private PlayerScoreRepository repository;

	// Top 5 players: most wins first, then highest total bonus
	@GetMapping("/top5")
	public List<LeaderboardEntry> top5() {
		return buildTop(repository.findAll(), 5);
	}

	/** Groups saved scores by player name and ranks them. Kept separate from the database so it is easy to test. */
	static List<LeaderboardEntry> buildTop(List<PlayerScore> scores, int limit) {
		// key = lower-case name, so "Aaa" and "aaa" count as the same player
		Map<String, long[]> totals = new LinkedHashMap<>(); // {wins, games, totalBonus}
		Map<String, String> displayNames = new LinkedHashMap<>();

		for (PlayerScore s : scores) {
			if (s.getUsername() == null || s.getUsername().isBlank()) {
				continue;
			}
			String key = s.getUsername().trim().toLowerCase();
			displayNames.putIfAbsent(key, s.getUsername().trim());
			long[] t = totals.computeIfAbsent(key, k -> new long[3]);

			// Rows saved before the "winner" column existed have no flag: the winner is the one with a bonus
			boolean won = s.getWinner() != null ? s.getWinner() : s.getBonus() > 0;
			if (won) {
				t[0]++;
			}
			t[1]++;
			t[2] += s.getBonus();
		}

		List<String> keys = new ArrayList<>(totals.keySet());
		keys.sort(Comparator.<String>comparingLong(k -> -totals.get(k)[0]) // more wins first
				.thenComparingLong(k -> -totals.get(k)[2]) // then higher total bonus
				.thenComparing(k -> displayNames.get(k).toLowerCase()));

		List<LeaderboardEntry> result = new ArrayList<>();
		for (int i = 0; i < keys.size() && i < limit; i++) {
			long[] t = totals.get(keys.get(i));
			result.add(new LeaderboardEntry(i + 1, displayNames.get(keys.get(i)), t[0], t[1], t[2]));
		}
		return result;
	}
}
