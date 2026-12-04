package com.timelessOrbit.gamestate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import com.timelessOrbit.repository.PlayerScoreRepository;

import jakarta.annotation.PreDestroy;

@Component // ✅ makes GameState managed by Spring
public class GameState {

	@Autowired
	SimpMessagingTemplate messagingTemplate;
	@Autowired
	PlayerScoreRepository repository;

	List<Player> waitingPlayers = new ArrayList<Player>();
	List<GameRoom> gameRooms = new ArrayList<GameRoom>();
	private int nextPlayerId = 0; // global counter
	private int nextRoomId = 0; // global room counter, never reused

	private List<PlayerScore> pastScores = new ArrayList<>();

	// ---- Network drop handling ----
	private static final long GRACE_SECONDS = 60; // how long we wait for a dropped player to return
	private static final long BOT_DELAY_MS = 2500; // pause before the server plays for an away player
	private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
	private final Map<String, int[]> sessionIndex = new ConcurrentHashMap<>(); // sessionId -> {roomId, playerId}
	private final Map<String, String> playerSession = new ConcurrentHashMap<>(); // "roomId:playerId" -> sessionId
	private final Map<String, ScheduledFuture<?>> graceTimers = new ConcurrentHashMap<>();
	private final Set<Integer> botPending = ConcurrentHashMap.newKeySet(); // rooms with an automatic move queued

	long firstPlayerJoinTime = 0;
	private final long timeoutMillis = 180000;// 2 * 60 * 1000; // configurable later

	public Player getCurrentPlayer(int roomId) {
		GameRoom room = getRoom(roomId);
		return room == null ? null : room.getCurrentPlayer();
	}

	// When a player joins, they go into waitingPlayers.
	public void addPlayer(Player p) {
		System.out.println("player info received from frontend: " + p);

		// ✅ Create backend Player with assigned ID
		Player player = new Player();
		player.setId(nextPlayerId++);
		player.setUsername(p.getUsername());
		player.setMobileNumber(p.getMobileNumber());
		System.out.println("Populated player with id : " + player);

		waitingPlayers.add(player);
		System.out.println("No of waiting players : " + waitingPlayers.size());

		// ✅ Convert to DTO
		PlayerDTO dto = new PlayerDTO(player.getId(), player.getUsername(), player.getPoints(),
				new ArrayList<>(player.getHand()) // defensive copy
		);

		// ✅ Broadcast to frontend
		messagingTemplate.convertAndSend("/topic/playerJoined", dto);

		// ✅ Track when the first player entered the queue
		if (waitingPlayers.size() == 1) {
			firstPlayerJoinTime = System.currentTimeMillis();
		}
	}

	// ✅ run every 30- seconds
	@Scheduled(fixedRate = 10000)
	public void scheduledRoomCheck() {
		System.out.println("inside scheduled : " + waitingPlayers.size());
		checkRoom(); // call your existing method
	}

	public void checkRoom() {
		System.out.println("waiting players for room allotment: " + waitingPlayers.size());
		long now = System.currentTimeMillis();

		while (!waitingPlayers.isEmpty()) {
			int size = waitingPlayers.size();

			if (size >= 4) {
				createRoom(4);
			} else if (size >=2 && (now - firstPlayerJoinTime) >= timeoutMillis) {
				createRoom(size);
			} else if (size == 1 && (now - firstPlayerJoinTime) >= timeoutMillis) {
				messagingTemplate.convertAndSend("/topic/lobbyStatus", "Only one player remaining, auto-adding player");
				break; // a lone player can't start a room; stop here or this loop never ends
			} else {
				break; // wait for more players or timeout
			}
		}
	}

	public void createRoom(int count) {
		GameRoom room = new GameRoom();
		room.setRepo(repository);
		int roomId = nextRoomId++; // unique id, never reused even after rooms end
		room.setId(roomId);

		// Random allocation of players.
		Collections.shuffle(waitingPlayers);
		// Assign players from waiting list
		for (int i = 0; i < count; i++) {
			if (!waitingPlayers.isEmpty()) {
				Player p = waitingPlayers.remove(0);
				p.setRoomId(roomId); // assign room number
//                p.setId(nextPlayerId++);      // assign unique player ID
				room.players.add(p);
			}
		}

		// Prepare and distribute cards
		room.prepare_card();
		room.distribute();
		gameRooms.add(room);

		System.out.println("✅ GameRoom " + roomId + " created with " + count + " players");

		// --- Shared broadcast: announce room creation ---
		GameRoomDTO dto = convertToDTO(room);
		room.setGameDTO(dto);
		messagingTemplate.convertAndSend("/topic/rooms", dto);

		System.out.println(dto);

		// If players are still waiting, reset join time
		if (!waitingPlayers.isEmpty()) {
			firstPlayerJoinTime = System.currentTimeMillis();
		}
	}

	public GameRoomDTO convertToDTO(GameRoom room) {
		GameRoomDTO dto = new GameRoomDTO();
		dto.setRoomId(room.getId());

		// Convert each Player to PlayerDTO
		List<PlayerDTO> playerDTOs = room.players.stream().map(p -> {
			return new PlayerDTO(p.getId(), p.getUsername(), p.getPoints(), new ArrayList<>(p.getHand()));
		}).toList();

		dto.setPlayers(playerDTOs);
		dto.setDiscardPile(new ArrayList<>(room.discardPile));
		dto.setDrawPile(new ArrayList<>(room.drawPile));

		// ✅ Add turn info
		dto.setCurrentPlayerId(room.players.isEmpty() ? -1 : room.getCurrentPlayer().getId());
		dto.setClockwise(room.clockwise);
		dto.setCurrentAara(room.getCurrentAara());
		dto.setWinner(room.winner);
		// Final scores (points + winner bonus) are filled once the game ends
		dto.setPlayerScore(new ArrayList<>(room.playerScore));
		dto.setAwayPlayerIds(room.getAwayPlayerIds());

		// ✅ Reset timer at start of each turn
		dto.setTurnTimeLeft(60);

		return dto;
	}

	// Access past scores
	public List<PlayerScore> getPastScores() {
		pastScores = repository.findAll();
		return pastScores;
	}

	public void playCard(int roomId, int playerId, Card card) {
		GameRoom room = getRoom(roomId);
		if (room == null) {
			System.out.println("Room not found: " + roomId);
			return;
		}
		synchronized (room) {
			playCardLocked(roomId, playerId, card);
			scheduleBotTurnIfNeeded(room);
		}
	}

	private void playCardLocked(int roomId, int playerId, Card card) {
		GameRoom room = getRoom(roomId);
		if (room == null) {
			return;
		}

		// Find player by ID
		Player player = room.getPlayers().stream().filter(p -> p.getId() == playerId).findFirst().orElse(null);

		if (player == null) {
			System.out.println("Player not found in room: " + playerId);
			return;
		}

		System.out.println("Inside game state => Player : " + player.getUsername());

		// Apply move
		room.playCard(player, card);

		// Broadcast updated room state
		GameRoomDTO dto = convertToDTO(room);
		messagingTemplate.convertAndSend("/topic/game/" + roomId, dto);

		// If winner exists, broadcast scoreboard
		broadcastScoreboardIfFinished(room);
		broadcastEvents(room);
	}

	public void drawCards(int roomId, GameMove move, boolean val) {
		drawCards(roomId, move, val, null);
	}

	/** penaltyReason (if given) is shown to all players, e.g. "ran out of time". */
	public void drawCards(int roomId, GameMove move, boolean val, String penaltyReason) {
		GameRoom room = getRoom(roomId);
		if (room == null) {
			System.out.println("Room not found: " + roomId);
			return;
		}
		synchronized (room) {
			drawCardsLocked(roomId, move, val, penaltyReason);
			scheduleBotTurnIfNeeded(room);
		}
	}

	private void drawCardsLocked(int roomId, GameMove move, boolean val, String penaltyReason) {
		GameRoom room = getRoom(roomId);
		if (room == null) {
			return;
		}

		Player player = room.getPlayers().stream().filter(p -> p.getId() == move.getPlayerId()).findFirst()
				.orElse(null);

		if (player == null) {
			System.out.println("Player not found: " + move.getPlayerId());
			return;
		}

		player.setPenalty(val);
		if (penaltyReason != null && room.winner == null && room.getCurrentPlayer() == player) {
			room.addEvent("PENALTY", player, "⚠️ " + player.getUsername() + " " + penaltyReason);
		}
		System.out.println("(Inside game state => Player : " + player.getUsername());

		room.drawCards(player);

		GameRoomDTO dto = convertToDTO(room);
		messagingTemplate.convertAndSend("/topic/game/" + roomId, dto);

		broadcastScoreboardIfFinished(room);
		broadcastEvents(room);
	}

	/**
	 * Sends the final scoreboard to the topic the frontend listens on:
	 * /topic/game/{roomId}/scoreboard (a plain list of scores).
	 */
	public void broadcastScoreboardIfFinished(GameRoom room) {
		if (room.winner != null && room.playerScore != null && !room.playerScore.isEmpty()) {
			System.out.println("🎉 Winner is: " + room.winner.getUsername());
			messagingTemplate.convertAndSend("/topic/game/" + room.getId() + "/scoreboard",
					new ArrayList<>(room.playerScore));
		}
	}

	// ======================= Game popups =======================

	/** Sends the things that happened during the last move (skip, reverse, penalty...) to the room's players. */
	private void broadcastEvents(GameRoom room) {
		for (Map<String, Object> event : room.drainEvents()) {
			messagingTemplate.convertAndSend("/topic/game/" + room.getId() + "/events", (Object) event);
		}
	}

	public void declareJaiJinendra(int roomId, int playerId) {
		GameRoom room = getRoom(roomId);
		if (room == null) {
			return;
		}
		synchronized (room) {
			Player player = room.getPlayers().stream().filter(p -> p.getId() == playerId).findFirst().orElse(null);
			if (player == null) {
				return;
			}
			room.declareJaiJinendra(playerId);
			room.addEvent("JAI_JINENDRA", player, "🙏 " + player.getUsername() + " declared Jai Jinendra!");
			broadcastEvents(room);
		}
	}

	// ======================= Network drop / rejoin =======================

	private String key(int roomId, int playerId) {
		return roomId + ":" + playerId;
	}

	private void broadcastRoom(GameRoom room) {
		messagingTemplate.convertAndSend("/topic/game/" + room.getId(), convertToDTO(room));
	}

	/**
	 * A client tells us "this connection is player X in room Y". Sent when entering a room and again
	 * after every automatic reconnect. If the player was marked away, they are back in the game.
	 */
	public void registerSession(String sessionId, int roomId, int playerId) {
		GameRoom room = getRoom(roomId);
		if (room == null || sessionId == null) {
			return;
		}
		synchronized (room) {
			boolean member = room.getPlayers().stream().anyMatch(p -> p.getId() == playerId);
			if (!member) {
				// Removed after the grace period (or never in this room): sending the room state lets
				// that client see it is no longer part of the game.
				broadcastRoom(room);
				return;
			}

			String k = key(roomId, playerId);
			String previous = playerSession.put(k, sessionId);
			sessionIndex.put(sessionId, new int[] { roomId, playerId });
			boolean reconnected = previous != null && !previous.equals(sessionId);
			if (reconnected) {
				sessionIndex.remove(previous); // a late disconnect event of the old connection is then ignored
			}

			boolean wasAway = room.isAway(playerId);
			if (wasAway) {
				cancelGraceTimer(k);
				room.setAway(playerId, false);
				System.out.println("✅ Player " + playerId + " is back in room " + roomId);
			}
			if (wasAway || reconnected) {
				broadcastRoom(room); // gives the returning client the current state
				scheduleBotTurnIfNeeded(room);
			}
		}
	}

	@EventListener
	public void onSessionDisconnect(SessionDisconnectEvent event) {
		handleDisconnect(event.getSessionId());
	}

	public void handleDisconnect(String sessionId) {
		int[] info = sessionIndex.remove(sessionId);
		if (info == null) {
			return; // not a game connection (lobby only) or already replaced by a newer one
		}
		int roomId = info[0];
		int playerId = info[1];
		String k = key(roomId, playerId);
		if (!sessionId.equals(playerSession.get(k))) {
			return; // the player already has a newer connection
		}
		playerSession.remove(k);

		GameRoom room = getRoom(roomId);
		if (room == null) {
			return;
		}
		synchronized (room) {
			boolean member = room.getPlayers().stream().anyMatch(p -> p.getId() == playerId);
			if (!member || room.winner != null || room.isAway(playerId)) {
				return; // game over, already removed, or already waiting for this player
			}
			room.setAway(playerId, true);
			System.out.println("📡 Player " + playerId + " lost connection in room " + roomId + ", waiting "
					+ GRACE_SECONDS + "s");
			graceTimers.put(k, scheduler.schedule(() -> graceExpired(roomId, playerId), GRACE_SECONDS,
					TimeUnit.SECONDS));
			broadcastRoom(room);
			scheduleBotTurnIfNeeded(room);
		}
	}

	private void graceExpired(int roomId, int playerId) {
		try {
			graceTimers.remove(key(roomId, playerId));
			GameRoom room = getRoom(roomId);
			if (room == null) {
				return;
			}
			synchronized (room) {
				if (!room.isAway(playerId)) {
					return; // they came back in time
				}
				if (room.winner != null) {
					room.setAway(playerId, false); // game already over, nothing to do
					return;
				}
				System.out.println("⏱️ Grace period over, removing player " + playerId + " from room " + roomId);
				handleLeave(roomId, playerId);
			}
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	/** Player leaves (button) or is removed (grace period over). Cards/winner rules live in GameRoom.removePlayer. */
	public void handleLeave(int roomId, int playerId) {
		GameRoom room = getRoom(roomId);
		if (room == null) {
			System.out.println("Room not found: " + roomId);
			return;
		}
		synchronized (room) {
			clearPresence(roomId, playerId);

			String result = room.removePlayer(playerId);
			if (result == null) {
				System.out.println("Player " + playerId + " is not in room " + roomId);
				return;
			}
			System.out.println("Player leaving room: " + result);

			// If the room is now empty, end it (there is no room state left to broadcast)
			if (room.getPlayers().isEmpty()) {
				endRoom(roomId);
				messagingTemplate.convertAndSend("/topic/game/" + roomId + "/end",
						"Room " + roomId + " has ended. Returning to home.");
				return;
			}

			broadcastRoom(room);
			// If the leave ended the game (2-player forfeit), send the final scoreboard too
			broadcastScoreboardIfFinished(room);
			scheduleBotTurnIfNeeded(room);
		}
	}

	private void cancelGraceTimer(String k) {
		ScheduledFuture<?> f = graceTimers.remove(k);
		if (f != null) {
			f.cancel(false);
		}
	}

	private void clearPresence(int roomId, int playerId) {
		String k = key(roomId, playerId);
		cancelGraceTimer(k);
		String sid = playerSession.remove(k);
		if (sid != null) {
			sessionIndex.remove(sid);
		}
		GameRoom room = getRoom(roomId);
		if (room != null) {
			room.setAway(playerId, false);
		}
	}

	private void clearRoomPresence(int roomId) {
		String prefix = roomId + ":";
		graceTimers.entrySet().removeIf(e -> {
			if (e.getKey().startsWith(prefix)) {
				e.getValue().cancel(false);
				return true;
			}
			return false;
		});
		playerSession.entrySet().removeIf(e -> {
			if (e.getKey().startsWith(prefix)) {
				sessionIndex.remove(e.getValue());
				return true;
			}
			return false;
		});
		botPending.remove(roomId);
	}

	/** If it is an away player's turn, the server plays for them after a short pause. */
	private void scheduleBotTurnIfNeeded(GameRoom room) {
		if (room.winner != null || room.getPlayers().isEmpty() || !room.hasPresentPlayer()) {
			return; // game over, or nobody is left to play against
		}
		Player current = room.getCurrentPlayer();
		if (!room.isAway(current.getId())) {
			return;
		}
		int roomId = room.getId();
		int playerId = current.getId();
		if (!botPending.add(roomId)) {
			return; // a move is already queued for this room
		}
		scheduler.schedule(() -> runBotTurn(roomId, playerId), BOT_DELAY_MS, TimeUnit.MILLISECONDS);
	}

	private void runBotTurn(int roomId, int playerId) {
		try {
			botPending.remove(roomId);
			GameRoom room = getRoom(roomId);
			if (room == null) {
				return;
			}
			synchronized (room) {
				if (room.winner != null || room.getPlayers().isEmpty()) {
					return;
				}
				Player current = room.getCurrentPlayer();
				if (current.getId() != playerId || !room.isAway(playerId)) {
					return; // turn moved on, or the player is back
				}
				System.out.println("🤖 Playing for away player " + current.getUsername());
				room.playBotTurn(current);
				broadcastRoom(room);
				broadcastScoreboardIfFinished(room);
				broadcastEvents(room);
				scheduleBotTurnIfNeeded(room);
			}
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	@PreDestroy
	public void shutdownScheduler() {
		scheduler.shutdownNow();
	}

	public List<GameRoom> getGameRooms() {
		return gameRooms;
	}

	// Convenience getter
	public GameRoom getRoom(int roomId) {
		// Rooms are looked up by their id, NOT by list position
		for (GameRoom room : gameRooms) {
			if (room.getId() == roomId) {
				return room;
			}
		}
		return null;
	}

	// Remove player by ID (from lobby or from any room)
	public String removePlayer(int id) {
		// First check waitingPlayers (lobby)
		for (Player p : waitingPlayers) {
			if (p.getId() == id) {
				waitingPlayers.remove(p);
				return p.getUsername() + " left the lobby.";
			}
		}
		// Then check active rooms
		for (GameRoom room : gameRooms) {
			if (room != null) {
				String result = room.removePlayer(id);
				if (result != null) {
					return result;
				}
			}
		}
		return "❌ Player with id " + id + " not found.";
	}

	// Return all players currently waiting in lobby
	public List<Player> getPlayers() {
		return new ArrayList<>(waitingPlayers);
	}
	
	@Scheduled(fixedRate = 30000) // runs every 30 seconds
	public void scheduledEndRoomCheck() {
	    long now = System.currentTimeMillis();

	    for (GameRoom room : new ArrayList<>(gameRooms)) {
	        if (room.getEndedAt() != null) {
	            long elapsed = now - room.getEndedAt()
	                .atZone(java.time.ZoneId.systemDefault())
	                .toInstant().toEpochMilli();

	            if (elapsed >= 3 * 60 * 1000) { // 3 minutes
	                System.out.println("⏳ Auto-ending room " + room.getId());
	                messagingTemplate.convertAndSend(
	                    "/topic/game/" + room.getId() + "/end",
	                    "Room " + room.getId() + " has ended. Returning to home."
	                );
	                endRoom(room.getId()); // remove room
	            }
	        }
	    }
	}

	public void endRoom(int roomId) {
		// Remove only this room; other rooms keep their ids
		gameRooms.removeIf(r -> r.getId() == roomId);
		clearRoomPresence(roomId);
	}
}
