package com.timelessOrbit.gamestate;

import java.util.ArrayList;
import java.util.List;


public class Player {
	private int id;
	private String username;
	private String mobileNumber; // optional if you need it
	private int points;
	private int roomId;

	// Cards currently in the player's hand
	public List<Card> hand = new ArrayList<>();

	private int handCount;
	private boolean saidJaiJinendra;
	private boolean penalty;
	private int winningBonus;

	// --- Constructors ---
	public Player() {
		this.points = 0;
		this.hand = new ArrayList<>();
		this.handCount = 0;
		this.saidJaiJinendra = false;
	}

	public Player(int id, String username, String mobileNumber, int points, List<Card> hand) {
		this.id = id;
		this.username = username;
		this.mobileNumber = mobileNumber;
		this.points = points;
		// Defensive copy: ensures Player has its own list
		this.hand = (hand != null) ? new ArrayList<>(hand) : new ArrayList<>();
		this.handCount = this.hand.size();
		this.saidJaiJinendra = false;
		this.penalty = false;
	}

	public Player(String username, String mobileNumber) {
		this.username = username;
		this.mobileNumber = mobileNumber;
		this.points = 0;
		this.hand = new ArrayList<>();
		this.saidJaiJinendra = false;
		this.penalty = false;
	}

	// --- Getters & Setters ---
	public int getId() {
		return id;
	}

	public void setId(int id) {
		this.id = id;
	}

	public String getUsername() {
		return username;
	}

	public void setUsername(String username) {
		this.username = username;
	}

	public String getMobileNumber() {
		return mobileNumber;
	}

	public void setMobileNumber(String mobileNumber) {
		this.mobileNumber = mobileNumber;
	}

	public int getPoints() {
		return points;
	}

	public void setPoints(int points) {
		this.points = points;
	}

	public int getRoomId() {
		return roomId;
	}

	public void setRoomId(int roomId) {
		this.roomId = roomId;
	}

	public List<Card> getHand() {
		return hand;
	}

	public void setHand(List<Card> hand) {
		this.hand = hand != null ? new ArrayList<>(hand) : new ArrayList<>();
		this.handCount = this.hand.size();
	}

	public int getHandCount() {
		return this.handCount = this.hand.size();
	}

	public int getWinningBonus() {
		return winningBonus;
	}

	public void setWinningBonus(int winningBonus) {
		this.winningBonus = winningBonus;
	}

	// --- Hand management methods ---
	/** Draw cards from draw pile */
	public void drawCards(List<Card> cards) {
		if (cards != null && !cards.isEmpty()) {
			this.hand.addAll(cards);
			this.handCount = this.hand.size(); // ✅ update count
		}
	}

	/** Discard a single card */
	public void discardCard(Card card) {
		if (card != null && this.hand.remove(card)) {
			this.handCount = this.hand.size(); // ✅ update count
		}
	}

	public boolean isSaidJaiJinendra() {
		return saidJaiJinendra;
	}

	public void setSaidJaiJinendra(boolean value) {
		this.saidJaiJinendra = value;
	}
	public boolean isPenalty() {
		return penalty;
	}
	public void setPenalty(boolean penalty) {
		this.penalty = penalty;
	}

	public boolean removeCard(Card card) {
	    // Try to remove the card
	    boolean removed = hand.removeIf(c -> c.aara == card.aara && c.dwar == card.dwar);
	    setHand(hand);

	    // Return whether removal succeeded
	    return removed;
	}

	public void addCard(Card c) {
		hand.add(c);
		System.out.println("card count after draw : " + getHandCount());
	}

	@Override
	public String toString() {
		return "Player [id=" + id + ", username=" + username + ", mobileNumber=" + mobileNumber + ", points=" + points
				+ ", roomId=" + roomId + ", hand=" + hand + ", handCount=" + handCount + ", winningBonus="
				+ winningBonus + "]";
	}
}