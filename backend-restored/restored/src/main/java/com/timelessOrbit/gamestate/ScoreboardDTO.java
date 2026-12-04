package com.timelessOrbit.gamestate;

import java.util.List;

public class ScoreboardDTO {
	private int roomId;
    private List<PlayerScore> scores;

    public ScoreboardDTO(int roomId, List<PlayerScore> scores) {
        this.roomId = roomId;
        this.scores = scores;
    }

    public int getRoomId() { return roomId; }
    public void setRoomId(int roomId) { this.roomId = roomId; }

    public List<PlayerScore> getScores() { return scores; }
    public void setScores(List<PlayerScore> scores) { this.scores = scores; }
}
