package com.timelessOrbit.gamestate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;

import com.timelessOrbit.repository.PlayerScoreRepository;

public class GameRoom {
	private int id;
	public List<Player> players;
	public List<Card> drawPile;
	public List<Card> discardPile;
	public List<PlayerScore> playerScore;
	// Players who left mid-game; they stay in the final standings
	private final List<PlayerScore> leftPlayerScores = new ArrayList<>();
	private Aara currentAara;
	public int currentPlayerIndex;

	public Player winner;

	private LocalDateTime createdAt; // ✅ when room is created
	private LocalDateTime endedAt; // ✅ when room ends
	private long activeRoomTime;
	public boolean clockwise;
	public boolean saidJaiJinendra;
	// Players who declared Jai Jinendra. A declaration only counts for that player's next action.
	private final Set<Integer> jaiJinendraDeclared = new HashSet<>();
	// Players whose connection dropped; the server plays for them until they return or time runs out
	private final Set<Integer> awayPlayerIds = ConcurrentHashMap.newKeySet();
	// Things that happened during a move (skip, reverse, penalty...). GameState sends them to the players as popups.
	private final List<Map<String, Object>> pendingEvents = new ArrayList<>();
	private GameEngine engine;
	private GameRoomDTO gameDTO = null;

	@Autowired
	PlayerScoreRepository repo;

	public void setRepo(PlayerScoreRepository repo) {
		this.repo = repo;
	}

	public GameRoom() {
		engine = new GameEngine(this);
		players = new ArrayList<>();
		drawPile = new ArrayList<>();
		discardPile = new ArrayList<>();
		playerScore = new ArrayList<>();
		currentPlayerIndex = 1;
		this.createdAt = LocalDateTime.now(); // ✅ capture creation time
		saidJaiJinendra = false;
		clockwise = true;
		winner = null;
	}

	public void setGameEngine(GameRoom room) {
		this.engine = new GameEngine(room);
	}

	public GameEngine getGameEngine() {
		return this.engine;
	}

	public GameRoomDTO getGameDTO() {
		return gameDTO;
	}

	public void setGameDTO(GameRoomDTO gameDTO) {
		this.gameDTO = gameDTO;
	}

	public int getId() {
		return id;
	}

	public void setId(int id) {
		this.id = id;
	}

	public Aara getCurrentAara() {
		return currentAara;
	}

	public void setCurrentAara(Aara currentAara) {
		this.currentAara = currentAara;
	}

	public boolean isDrawPileEmpty() {
		return drawPile.isEmpty();
	}

	public Player getCurrentPlayer() {
		return players.get(currentPlayerIndex);
	}

	public LocalDateTime getCreatedAt() {
		return this.createdAt;
	}

	public void setEndedAt(LocalDateTime time) {
		this.endedAt = time;
	}

	public LocalDateTime getEndedAt() {
		return this.endedAt;
	}

	public void setActiveRoomTime(long activeTime) {
		this.activeRoomTime = activeTime;
	}

	public long getActiveRoomTime() {
		return this.activeRoomTime;
	}

	public void setSaidJaiJinendra(boolean b) {
		this.saidJaiJinendra = b;
	}

	public boolean getSaidJaiJinendra() {
		return this.saidJaiJinendra;
	}

	public Player getNextPlayer(int currentPlayerId) {
		int index = -1;
		for (int i = 0; i < players.size(); i++) {
			if (players.get(i).getId() == currentPlayerId) {
				index = i;
				break;
			}
		}
		if (index == -1)
			return null;

		int nextIndex;
		if (clockwise) {
			nextIndex = (index + 1) % players.size();
		} else {
			nextIndex = (index - 1 + players.size()) % players.size();
		}
		return players.get(nextIndex);
	}

	public boolean isGameOver() {
		return drawPile.isEmpty();
	}

	public List<Player> getPlayers() {
		return players;
	}

	public void nextTurn() {
		if (clockwise) {
			currentPlayerIndex = (currentPlayerIndex + 1) % players.size();
		} else {
			currentPlayerIndex = (currentPlayerIndex - 1 + players.size()) % players.size();
		}
	}

	public void prepare_card() {
		for (Aara a : Aara.values()) {
			for (Dwar d : Dwar.values()) {
				if (d == Dwar.COLOR_CHANGE && (a == Aara.SECOND || a == Aara.FOURTH || a == Aara.SIXTH))
					continue;
				if (d == Dwar.COLOR_CHANGE_ADD4 && (a == Aara.FIRST || a == Aara.THIRD || a == Aara.FIFTH))
					continue;

				drawPile.add(new Card(a, d));
			}
		}
		int x = 1;
		for (Card card : drawPile) {
			System.out.println(x++ + " : " + card);
		}
	}

	public void distribute() {
		Collections.shuffle(drawPile);

		// Deal 5 cards one by one in rotation
		for (int round = 0; round < 5; round++) {
			for (Player p : players) {
				p.getHand().add(drawPile.remove(0));
			}
		}
		discardPile.add(drawPile.remove(0));
		setCurrentAara(discardPile.get(discardPile.size() - 1).aara);
		players.forEach(p -> {
			System.out.println("Cards in " + p.getUsername() + " hand : ");
			p.getHand().forEach(card -> System.out.println(card));
		});
	}

	public void playCard(Player player, Card card) {
		playCardInternal(player, card);
		ensureDrawPileForNextTurn();
	}

	/**
	 * Runs after every move, i.e. before the next player's turn:
	 * - draw pile empty -> keep the top discard card, shuffle the rest into the draw pile
	 * - nothing left to reshuffle (discard pile only has its open card) -> end the game
	 *   and resolve the winner as usual (lowest hand points).
	 */
	private void ensureDrawPileForNextTurn() {
		if (winner != null || players.isEmpty() || !drawPile.isEmpty()) {
			return;
		}
		if (!reshuffleDiscardIntoDraw()) {
			System.out.println("⚠️ Draw pile and discard pile are both used up, ending the game.");
			winner = resolveEndgame();
		}
	}

	private void playCardInternal(Player player, Card card) {
		if (winner != null) {
			return; // game already finished
		}
		System.out.println("inside game room: " + card);
		System.out.println("current player : " + player.getUsername());
		Card top = discardPile.get(discardPile.size() - 1);
		System.out.println("Jai Jinendra : " + getSaidJaiJinendra());

		// Only allow if it's the player's turn
		if (player != getCurrentPlayer()) {
			System.out.println("player not matched");
			return;
		}

		boolean isLastCard = player.getHand().size() == 1;
		// The declaration only counts for this one action, so consume it now
		boolean declared = jaiJinendraDeclared.remove(player.getId());
		boolean validMove = engine.isValidMove(card, top);

		// Playing the last card without declaring Jai Jinendra: the card is not played,
		// the player gets a penalty card and the turn moves on
		if (validMove && isLastCard && !declared) {
			applyJaiJinendraPenalty(player);
			return;
		}

		// Validate move
		if (validMove) {
			boolean removed = player.removeCard(card);

			if (removed) {
				discardPile.add(card);
				setCurrentAara(card.aara);
				System.out.println("current top discard : " + card);

				engine.applyAction(card);

				// Endgame check
				if (player.getHand().isEmpty()) {
					winner = resolveEndgame();
				} else {
					engine.nextPlayer();
				}
			} else {
				System.out.println("Card not found in hand!");
			}
		} else {
			System.out.println("Invalid move, drawing cards...");
			addEvent("PENALTY", player, "⚠️ " + player.getUsername()
					+ " played a card that doesn't match and draws a card.");
			drawCardsInternal(player);
		}
	}

	public void addEvent(String type, Player player, String message) {
		Map<String, Object> event = new HashMap<>();
		event.put("type", type);
		event.put("roomId", id);
		event.put("playerId", player == null ? -1 : player.getId());
		event.put("message", message);
		pendingEvents.add(event);
	}

	public List<Map<String, Object>> drainEvents() {
		List<Map<String, Object>> copy = new ArrayList<>(pendingEvents);
		pendingEvents.clear();
		return copy;
	}

	public boolean isAway(int playerId) {
		return awayPlayerIds.contains(playerId);
	}

	public void setAway(int playerId, boolean away) {
		if (away) {
			awayPlayerIds.add(playerId);
		} else {
			awayPlayerIds.remove(playerId);
		}
	}

	public List<Integer> getAwayPlayerIds() {
		return new ArrayList<>(awayPlayerIds);
	}

	/** True if at least one player in the room is still connected. */
	public boolean hasPresentPlayer() {
		for (Player p : players) {
			if (!awayPlayerIds.contains(p.getId())) {
				return true;
			}
		}
		return false;
	}

	/** Plays one automatic move for a player who is away (disconnected). */
	public void playBotTurn(Player player) {
		if (winner != null || players.isEmpty() || player != getCurrentPlayer()) {
			return;
		}
		Card pick = chooseBotCard(player);
		if (pick != null) {
			playCard(player, pick);
		} else {
			drawCards(player);
		}
	}

	private Card chooseBotCard(Player player) {
		// Never play the last card for an absent player: they can't say Jai Jinendra
		if (player.getHand().size() <= 1) {
			return null;
		}
		Card top = discardPile.get(discardPile.size() - 1);
		Card best = null;
		for (Card c : player.getHand()) {
			if (!engine.isValidMove(c, top)) {
				continue;
			}
			if (c.getType() != CardType.WILD) {
				return c; // prefer a normal/action card
			}
			if (best == null) {
				best = c; // keep the first wild card as a fallback
			}
		}
		if (best != null) {
			best.newAara = mostCommonAara(player, best); // wild cards need a chosen colour
		}
		return best;
	}

	private Aara mostCommonAara(Player player, Card exclude) {
		Map<Aara, Integer> counts = new HashMap<>();
		for (Card c : player.getHand()) {
			if (c != exclude && c.getAara() != null) {
				counts.merge(c.getAara(), 1, Integer::sum);
			}
		}
		Aara best = exclude.getAara();
		int bestCount = 0;
		for (Map.Entry<Aara, Integer> e : counts.entrySet()) {
			if (e.getValue() > bestCount) {
				best = e.getKey();
				bestCount = e.getValue();
			}
		}
		return best;
	}

	/** Called when a player presses the Jai Jinendra button. */
	public void declareJaiJinendra(int playerId) {
		jaiJinendraDeclared.add(playerId);
	}

	/**
	 * Penalty for playing the last card without saying Jai Jinendra:
	 * the player keeps their card, draws one penalty card, and the turn is forwarded.
	 */
	private void applyJaiJinendraPenalty(Player player) {
		System.out.println("Penalty: " + player.getUsername() + " did not declare Jai Jinendra!");
		addEvent("PENALTY", player, "⚠️ " + player.getUsername()
				+ " played the last card without saying Jai Jinendra and gets 1 penalty card.");
		if (drawPile.isEmpty()) {
			reshuffleDiscardIntoDraw();
		}
		if (!drawPile.isEmpty()) {
			player.addCard(drawPile.remove(0));
		}
		engine.nextPlayer(); // turn always moves on after this penalty
	}

	/**
	 * When the draw pile runs out, keep the top discard card in play and
	 * shuffle the rest of the discard pile back into the draw pile.
	 * Returns true if any cards were moved.
	 */
	public boolean reshuffleDiscardIntoDraw() {
		if (discardPile.size() <= 1) {
			return false; // nothing to reuse, every other card is in a player's hand
		}
		Card top = discardPile.remove(discardPile.size() - 1);
		for (Card c : discardPile) {
			c.newAara = null; // forget the colour chosen when this wild card was played
		}
		drawPile.addAll(discardPile);
		discardPile.clear();
		discardPile.add(top);
		Collections.shuffle(drawPile);
		System.out.println("♻️ Draw pile was empty. Reshuffled " + drawPile.size() + " cards from discard pile.");
		return true;
	}

	public Player drawCards(Player player) {
		Player result = drawCardsInternal(player);
		ensureDrawPileForNextTurn();
		return result;
	}

	private Player drawCardsInternal(Player player) {
		if (winner != null) {
			return null; // game already finished
		}
		System.out.println("Subscribed player : " + player.getUsername());
		System.out.println("Current player : " + getCurrentPlayer().getUsername());

		if (player != getCurrentPlayer()) {
			System.out.println("Not this player's turn!");
			return null; // enforce turn order
		}
		jaiJinendraDeclared.remove(player.getId()); // drawing uses up any declaration

		// Draw pile empty? Recycle the discard pile before giving up
		if (drawPile.isEmpty()) {
			reshuffleDiscardIntoDraw();
		}

		if (!drawPile.isEmpty()) {
			Card c = drawPile.remove(0);
			player.addCard(c);

			if (!engine.isValidMove(c, discardPile.get(discardPile.size() - 1))) {
				engine.nextPlayer();
			}

			System.out.println("remaining cards: " + drawPile.size());
		} else {
			System.out.println("⚠️ Draw pile empty, resolving endgame.");
			return resolveEndgame();
		}
		return null;
	}

	public String removePlayer(int playerId) {
		int removedIndex = -1;
		for (int i = 0; i < players.size(); i++) {
			if (players.get(i).getId() == playerId) {
				removedIndex = i;
				break;
			}
		}
		if (removedIndex == -1) {
			return null;
		}

		Player toRemove = players.get(removedIndex);
		awayPlayerIds.remove(playerId);
		boolean gameInProgress = (winner == null);

		if (gameInProgress && players.size() == 2) {
			// Only 2 players and one leaves: the other player wins
			Player remaining = players.get(1 - removedIndex);
			declareWinnerByForfeit(remaining, toRemove);
		} else if (gameInProgress && players.size() > 2) {
			// 3+ players: the leaver's cards go back into the draw pile, game continues
			leftPlayerScores.add(new PlayerScore(toRemove.getId(), toRemove.getUsername(), toRemove.getMobileNumber(),
					calculatePoints(toRemove), toRemove.getRoomId(), 0));
			drawPile.addAll(toRemove.getHand());
			toRemove.getHand().clear();
			Collections.shuffle(drawPile);
			System.out.println("♻️ " + toRemove.getUsername() + " left, their cards were added to the draw pile.");
		}

		players.remove(removedIndex);

		// Keep currentPlayerIndex pointing at a valid player
		if (players.isEmpty()) {
			currentPlayerIndex = 0;
		} else {
			if (removedIndex < currentPlayerIndex) {
				currentPlayerIndex--; // everyone after the removed player shifted down
			} else if (removedIndex == currentPlayerIndex && !clockwise) {
				currentPlayerIndex--; // the leaver's turn: next player is the one before
			}
			int size = players.size();
			currentPlayerIndex = ((currentPlayerIndex % size) + size) % size;
		}
		return toRemove.getUsername() + " left the room.";
	}

	/**
	 * Ends the game when the opponent leaves a 2-player game.
	 * The leaver's remaining cards count as the winner's bonus.
	 */
	private void declareWinnerByForfeit(Player remaining, Player leaver) {
		setEndedAt(LocalDateTime.now());
		activeRoomTime = Duration.between(getCreatedAt(), getEndedAt()).getSeconds();
		setActiveRoomTime(activeRoomTime);

		remaining.setPoints(calculatePoints(remaining));
		leaver.setPoints(calculatePoints(leaver));
		int bonus = leaver.getPoints();
		remaining.setWinningBonus(bonus);
		this.winner = remaining;

		playerScore.clear();
		for (Player p : List.of(remaining, leaver)) {
			PlayerScore score = new PlayerScore(p.getId(), p.getUsername(), p.getMobileNumber(), p.getPoints(),
					p.getRoomId(), activeRoomTime);
			score.setBonus(p == remaining ? bonus : 0);
			score.setWinner(p == remaining);
			repo.save(score);
			playerScore.add(score);
		}
		addLeftPlayersToScores();
		System.out.println("🏁 " + leaver.getUsername() + " left. Winner by forfeit: " + remaining.getUsername()
				+ " with bonus " + bonus);
	}

	/** Adds players who left mid-game to the final standings (no bonus). */
	private void addLeftPlayersToScores() {
		for (PlayerScore ls : leftPlayerScores) {
			ls.setActiveRoomTime(activeRoomTime);
			ls.setBonus(0);
			repo.save(ls);
			playerScore.add(ls);
		}
	}

	public int calculatePoints(Player p) {
		int sum = 0;
		for (Card c : p.getHand()) {
			sum += c.getPointValue();
		}
		return sum;
	}

	public Player resolveEndgame() {
		if (winner != null && endedAt != null) {
			return winner; // already resolved, don't save scores twice
		}
//		Player winner = null;
		setEndedAt(LocalDateTime.now());
		activeRoomTime = Duration.between(getCreatedAt(), getEndedAt()).getSeconds();
		setActiveRoomTime(activeRoomTime);

		int lowestHandPoints = Integer.MAX_VALUE;

		// Step 1: Calculate points for each player
		for (Player p : players) {
			int points = calculatePoints(p);
			p.setPoints(points);
			if (points < lowestHandPoints) {
				lowestHandPoints = points;
				this.winner = p;
			}
		}

		// Step 2: Calculate bonus = sum of other players’ card values
		int bonus = players.stream().filter(p -> p != this.winner).flatMap(p -> p.getHand().stream())
				.mapToInt(Card::getPointValue).sum();

		// Step 3: Assign bonus to winner, 0 to others
		if (winner != null) {
			winner.setWinningBonus(bonus); // winner gets bonus
//	        winner.setPoints(winner.getPoints() + bonus); // add bonus to winner’s points

			playerScore.clear(); // avoid duplicates

			for (Player p : getPlayers()) {
				PlayerScore score = new PlayerScore(p.getId(), p.getUsername(), p.getMobileNumber(), p.getPoints(),
						p.getRoomId(), activeRoomTime);

				// Assign bonus field correctly
				if (p == winner) {
					score.setBonus(bonus);
				} else {
					score.setBonus(0);
				}
				score.setWinner(p == winner);

				repo.save(score);
				playerScore.add(score);
			}

			addLeftPlayersToScores();

			System.out.println("🏁 Endgame triggered. Winner: " + winner.getUsername() + " with bonus " + bonus);
		}

		return winner;
	}

	public Player getWinner() {
	    return this.winner;
	}
	public GameRoomDTO toDTO() {
		GameRoomDTO dto = new GameRoomDTO();
		dto.setRoomId(this.id);
		// Convert each Player to PlayerDTO
		List<PlayerDTO> playerDTOs = new ArrayList<>();
		for (Player p : this.players) {
			PlayerDTO pdto = new PlayerDTO();
			pdto.setId(p.getId());
			pdto.setUsername(p.getUsername());
			pdto.setPoints(p.getPoints());
			pdto.setHand(new ArrayList<>(p.getHand())); // shallow copy of hand
			playerDTOs.add(pdto);
		}
		dto.setPlayers(playerDTOs);
		dto.setDrawPile(new ArrayList<>(this.drawPile));
		dto.setDiscardPile(new ArrayList<>(this.discardPile));
		dto.setCurrentPlayerId(this.players.isEmpty() ? -1 : this.players.get(currentPlayerIndex).getId());
		dto.setPlayerScore(new ArrayList<>(this.playerScore));
		if (!this.players.isEmpty()) {
			System.out.println("current player : " + this.players.get(currentPlayerIndex).getUsername());
		}
		dto.setWinner(this.winner);
		dto.setAwayPlayerIds(getAwayPlayerIds());
		dto.setClockwise(this.clockwise);
		dto.setCurrentAara(this.currentAara);

		return dto;
	}

	
	@Override
	public String toString() {
		return "GameRoom [id=" + id + ", players=" + players + ", drawPile=" + drawPile + ", discardPile=" + discardPile
				+ ", currentAara=" + currentAara + ", currentPlayerIndex=" + currentPlayerIndex + ", clockwise="
				+ clockwise + "]";
	}
}
