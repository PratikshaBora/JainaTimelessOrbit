package com.timelessOrbit.controller;

import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.SendTo;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.server.ResponseStatusException;

import com.timelessOrbit.gamestate.GameMove;
import com.timelessOrbit.gamestate.GameRoom;
import com.timelessOrbit.gamestate.GameRoomDTO;
import com.timelessOrbit.gamestate.GameState;
import com.timelessOrbit.gamestate.Player;
import com.timelessOrbit.gamestate.PlayerDTO;

@Controller
@CrossOrigin(origins = "http://localhost:8100",allowCredentials = "true")
public class GameController {
	
	@Autowired
    private GameState gameState;
	@Autowired
    private SimpMessagingTemplate messagingTemplate;

    // --- Lobby Management ---
    @MessageMapping("/join")
    @SendTo("/topic/lobby")
    public List<Player> join(Player player) {
    	System.out.println("Player : "+player.getUsername());
        gameState.addPlayer(player);
        return new ArrayList<Player>(gameState.getPlayers());
    }
    
    @MessageMapping("/leaveLobby")
    @SendTo("/topic/lobby")
    public List<Player> leaveLobby(Player player) {
        gameState.removePlayer(player.getId());
        return new ArrayList<>(gameState.getPlayers());
    }

    @MessageMapping("/lobbyStatus")
    @SendTo("/topic/lobby")
    public List<Player> lobbyStatus() {
        return new ArrayList<>(gameState.getPlayers());
    }
    
// --- Core gameplay: always broadcast GameRoomDTO to /topic/game/{roomId} ---
    @MessageMapping("/game/{roomId}/play")
    public void playCard(@DestinationVariable int roomId, GameMove move) {
//    	if(!gameState.getGameRooms().contains(move.getRoomId())) return;
        gameState.playCard(roomId, move.getPlayerId(), move.getCard()); // use the room from the topic path
    }
    
    @MessageMapping("/game/{roomId}/draw")
    public void drawCard(@DestinationVariable int roomId, GameMove move) {
//    	if(!gameState.getGameRooms().contains(move.getRoomId())) return;
        gameState.drawCards(roomId,move,false);
    }
    @MessageMapping("/game/{roomId}/jaiJinendra")
    public void jaiJinendra(@DestinationVariable int roomId, GameMove move) {
        GameRoom room = gameState.getRoom(roomId);
        if (room != null) {
            // Find the player by ID instead of using it as a list index
            Player player = room.getPlayers().stream()
                    .filter(p -> p.getId() == move.getPlayerId())
                    .findFirst()
                    .orElse(null);

            if (player != null) {
                // Mark THIS player as having said JJ (not the whole room)
                gameState.declareJaiJinendra(roomId, player.getId());
                String message = player.getUsername() + " has declared Jai Jinendra!";
                System.out.println(message);
            
                // ✅ Broadcast to all players in the room
                messagingTemplate.convertAndSend("/topic/game/" + roomId + "/jaiJinendra", message);
                
            } else {
                System.out.println("Player with ID " + move.getPlayerId() + " not found in room " + roomId);
            }
//                // Create a DTO or simple message
////            String message = room.players.get(move.getPlayerId()).getUsername() + " has declared Jai Jinendra!";
//            // Broadcast to all players in the room
//            System.out.println(room.players.get(move.getPlayerId()).getUsername()+" declared jai jinendra");
//          // messagingTemplate.convertAndSend("/topic/game/" + roomId + "/jaiJinendra", message);
        }
    }
    @MessageMapping("/game/{roomId}/autoPenaltyDraw")
    public void autoPenaltyDraw(@DestinationVariable int roomId, GameMove move) {
    	System.out.println("inside auto penalty method");
    	gameState.drawCards(roomId, move, true, "ran out of time and draws a penalty card.");
    }
    @MessageMapping("/game/{roomId}/jjTimeoutPenalty")
    public void jjTimeoutPenalty(@DestinationVariable int roomId, GameMove move) {
    	System.out.println("inside jai jinendra penalty method");
    	gameState.drawCards(roomId, move, true, "didn't say Jai Jinendra in time and draws a penalty card.");
    }
    @GetMapping("/room/{id}")
    public GameRoomDTO getRoom(@PathVariable int id) {
        GameRoom room = gameState.getRoom(id);
        if (room == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Room not found");
        }
        return room.toDTO(); // convert to GameRoomDTO
    }
    @MessageMapping("/game/{roomId}/leave")
    public void leaveRoom(@DestinationVariable int roomId, PlayerDTO player) {
        gameState.handleLeave(roomId, player.getId());
    }

    // Sent when a client enters a room and again after every automatic reconnect,
    // so the server knows which connection belongs to which player.
    @MessageMapping("/game/{roomId}/register")
    public void register(@DestinationVariable int roomId, GameMove move, SimpMessageHeaderAccessor headers) {
        gameState.registerSession(headers.getSessionId(), roomId, move.getPlayerId());
    }
}