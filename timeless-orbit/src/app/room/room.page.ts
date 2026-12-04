import { Component, NgZone, OnDestroy, OnInit } from '@angular/core';
import { ActivatedRoute, Router } from '@angular/router';
import { WebsocketService } from '../services/websocket.service';
import { PlayerService } from '../services/player.service';
import { Card, PlayerDTO, GameRoomDTO } from '../models/game.models';
import { StompSubscription } from '@stomp/stompjs';
import { MessagePayload } from '../models/message-payload';
import { Observable, Subscription } from 'rxjs';
import { AlertController, ToastController } from '@ionic/angular';

type OpponentSlots = {
  top?: PlayerDTO & { handCount: number; isTurn: boolean };
  right?: PlayerDTO & { handCount: number; isTurn: boolean };
  left?: PlayerDTO & { handCount: number; isTurn: boolean };
};

@Component({
  selector: 'app-room',
  templateUrl: './room.page.html',
  styleUrls: ['./room.page.scss'],
  standalone: false
})
export class RoomPage implements OnInit, OnDestroy {

  players: (PlayerDTO & { handCount: number; isTurn: boolean; hand?: Card[] })[] = [];
  opponentsBySlot: OpponentSlots = {};
  activePlayer?: PlayerDTO;
  isMyTurn = false;

  currentUser: MessagePayload | null = null;
  currentUserName = '';
  myPlayer?: PlayerDTO;
  myPlayerId = 0;
  myHand: Card[] = [];
  selectedCard?: Card;

  drawPile: Card[] = [];
  discardPile: Card[] = [];
  topDiscardCard?: Card;
  drawPileCount = 0;
  discardPileCount = 0;

  timeLeft = 60;
  turnTimer = 60;
  jjTimer = 60;
  private turnInterval: any;
  private jjInterval: any;

  roomId!: number;
  private roomSub?: Subscription;
  private scoreboardSub?: Subscription;
  private messageSub?: Subscription;
  private eventSub?: Subscription;
  private eventQueue: any[] = [];
  private showingEvent = false;
  private pendingScores: any[] | null = null;
  private winnerFallbackTimer: any;
  private navigatedToWinner = false;
  roomData!: GameRoomDTO;
  isRoomLoaded = false;
  currentAara ='';
  winner ?: PlayerDTO;

  isDrawing = false;
  cardJustPlayed = false;

  private hasSaidJJ = false;

  constructor(
    private router: Router,
    private route: ActivatedRoute,
    private wsService: WebsocketService,
    private playerService: PlayerService,
    private alertCtrl: AlertController,
    private toastCtrl: ToastController,
    private ngZone: NgZone
  ) {}

  ngOnInit() {
    const nav = this.router.getCurrentNavigation();
    const state = nav?.extras.state as { room: GameRoomDTO; username?: string };

    this.currentUser = this.playerService.getCurrentUser();
    if (this.currentUser) {
      this.myPlayerId = this.currentUser.id;
      this.currentUserName = this.currentUser.username;
    } else {
      this.router.navigate(['/home']);
      return;
    }

    if (state?.room) {
      // ✅ Apply snapshot immediately
      this.roomData = state.room;
      this.roomId = state.room.roomId;
      localStorage.setItem('roomId', String(this.roomId));   // ✅ save
      this.isRoomLoaded = true;
      this.winner = state.room.winner;
      this.applyState(state.room);
    } else {
      // ✅ Fallback: get roomId from route params
      const idParam = this.route.snapshot.paramMap.get('id');
      if (!idParam) {
        console.error('No roomId found in route params');
        this.router.navigate(['/home']);
        return;
      }
      this.roomId = +idParam;
    }
    // ✅ Always subscribe to room updates
    console.log("Current Room ID : ",this.roomId);
    this.wsService.subscribeToGameRoom(this.roomId);
    // Start clean: forget any winner data left over from a previous game
    sessionStorage.removeItem('winnerData');
    this.roomSub = this.wsService.getGameRoomUpdates().subscribe(room => {
      // The service replays the last update it saw (possibly from ANOTHER room), so ignore other rooms
      if (room && room.roomId === this.roomId) {
        if (this.wasRemovedFromGame(room)) {
          this.handleRemovedFromGame();
          return;
        }
        this.roomData = room;
        this.isRoomLoaded = true;
        this.applyState(room);
      }
    });
    // ✅ Listen for scoreboard updates
    this.wsService.subscribeToScoreboard(this.roomId);
    // Tell the server which player this connection is (re-sent automatically after a reconnect)
    this.wsService.registerInRoom(this.roomId, this.myPlayerId);

    // Popups for skip, reverse, penalty, Jai Jinendra...
    this.wsService.subscribeToRoomEvents(this.roomId);
    this.eventSub = this.wsService.roomEvents$.subscribe(event => {
      if (event && event.roomId === this.roomId) {
        this.queueGameEvent(event);
      }
    });
    this.scoreboardSub = this.wsService.scoreboard$.subscribe(update => {
      if (update && update.roomId === this.roomId && update.scores.length > 0) {
        this.pendingScores = this.rankScores(update.scores);
        console.log('Final scoreboard with ranks:', this.pendingScores);
        // Only go to the winner page once the game is actually over
        this.tryGoToWinner();
      }
    });

    this.messageSub = this.wsService.messageSubject$.subscribe(msg => {
      if(msg){
        this.showJaiJinendraAlert(msg);
      }
    });
  }

  private rankScores(scores: any[]): any[] {
    // Players still in the room finish first; anyone who left mid-game is listed after them
    const presentIds = (this.roomData?.players ?? []).map(p => p.id);
    const isPresent = (s: any) => presentIds.length === 0 || presentIds.includes(s.playerId);

    // Points are penalty points (value of cards left in hand), so lowest is best
    const present = scores.filter(isPresent).sort((a, b) => a.points - b.points);
    const left = scores.filter(s => !isPresent(s)).sort((a, b) => a.points - b.points);

    let rank = 1;
    let lastPoints: number | null = null;
    const rankedPresent = present.map((player, index) => {
      if (player.points !== lastPoints) {
        rank = index + 1;
      }
      lastPoints = player.points;
      return { ...player, rank };
    });
    const rankedLeft = left.map((player, index) => ({
      ...player,
      rank: rankedPresent.length + index + 1,
      left: true
    }));
    return [...rankedPresent, ...rankedLeft];
  }

  private putWinnerFirst(scores: any[]): any[] {
    const w = this.winner;
    if (!w) return scores;
    // Compare player ids only. Do NOT compare x.id: on a score row that is the database row id,
    // which can equal some other player's id and would wrongly hide that player.
    const isWinner = (x: any) => x.playerId != null ? x.playerId === w.id : x.username === w.username;

    const winnerEntry = scores.find(isWinner) ?? { playerId: w.id, username: w.username, points: w.points ?? 0, bonus: 0 };
    const others = scores.filter(x => !isWinner(x));

    // Winner is rank 1; the rest keep their order. Ties only share a rank among players who stayed.
    let rank = 2;
    let lastPoints: number | null = null;
    const rankedOthers = others.map((x, i) => {
      if (x.left) {
        return { ...x, rank: i + 2 };
      }
      if (x.points !== lastPoints) rank = i + 2;
      lastPoints = x.points;
      return { ...x, rank };
    });
    return [{ ...winnerEntry, rank: 1 }, ...rankedOthers];
  }

  /** Navigate to /winner once the game has a winner AND we have scores. */
  private tryGoToWinner(force = false): void {
    if (this.navigatedToWinner || !this.winner) return;

    let scores = this.pendingScores;
    if (!scores) {
      if (!force) return;
      // Fallback: backend scoreboard didn't arrive, build it from the room snapshot
      const players = this.roomData?.players ?? [];
      const bonus = players.filter(p => p.id !== this.winner?.id).reduce((sum, p) => sum + (p.points ?? 0), 0);
      scores = this.rankScores(players.map(p => ({
        playerId: p.id,
        username: p.username,
        points: p.points ?? 0,
        bonus: p.id === this.winner?.id ? bonus : 0
      })));
    }

    // The winner is whoever finished their cards first (sent by the backend as room.winner),
    // not the player with the most points. Put them first in the standings.
    scores = this.putWinnerFirst(scores);

    // Attach each player's remaining cards so the winner page can show how the points were counted
    const cardsById: { [id: number]: any[] } = {};
    (this.roomData?.players ?? []).forEach(p => {
      cardsById[p.id] = (p.hand ?? []).map(c => ({
        imageURL: c.imageURL, aara: c.aara, dwar: c.dwar, pointValue: c.pointValue
      }));
    });
    scores = scores.map(s => ({ ...s, cards: cardsById[s.playerId] ?? [] }));

    this.navigatedToWinner = true;
    clearTimeout(this.winnerFallbackTimer);
    const payload = { scores, roomId: this.roomId, myPlayerId: this.myPlayerId };
    sessionStorage.setItem('winnerData', JSON.stringify(payload));

    // Close any open alert (Jai Jinendra / Game Over) so it doesn't cover the winner page
    this.alertCtrl.getTop()
      .then(top => top ? this.alertCtrl.dismiss() : undefined)
      .catch(() => {})
      .finally(() => {
        this.ngZone.run(() => this.router.navigate(['/winner'], { state: payload }));
      });
  }

  // Events are shown one after another so two quick events don't cover each other
  private queueGameEvent(event: any) {
    if (this.eventQueue.length >= 6) {
      this.eventQueue.shift();
    }
    this.eventQueue.push(event);
    this.showNextGameEvent();
  }

  private async showNextGameEvent() {
    if (this.showingEvent) return;
    this.showingEvent = true;
    while (this.eventQueue.length) {
      const event = this.eventQueue.shift();
      const toast = await this.toastCtrl.create({
        message: event.message,
        duration: 2500,
        position: 'middle',
        color: this.eventColor(event.type)
      });
      await toast.present();
      await toast.onDidDismiss();
    }
    this.showingEvent = false;
  }

  private eventColor(type: string): string {
    switch (type) {
      case 'PENALTY': return 'danger';
      case 'JAI_JINENDRA': return 'success';
      default: return 'warning'; // skip, reverse, +2 / +4
    }
  }

  async showJaiJinendraAlert(message: string) {
    const alert = await this.alertCtrl.create({
      header: '🙏 Jai Jinendra!',
      message: message, // e.g. "PlayerX has declared Jai Jinendra!"
      buttons: ['OK']
    });
    await alert.present();
  }

  ngOnDestroy() {
    clearInterval(this.turnInterval);
    clearInterval(this.jjInterval);
    this.roomSub?.unsubscribe();
    this.scoreboardSub?.unsubscribe();
    this.messageSub?.unsubscribe();
    this.eventSub?.unsubscribe();
    this.eventQueue = [];
    clearTimeout(this.winnerFallbackTimer);

    if (this.roomId) {
      // ✅ Clean up all WebSocket subscriptions for this room
      this.wsService.unsubscribeRoom(this.roomId);
    }
  }

  isAway(playerId: number): boolean {
    return !!this.roomData?.awayPlayerIds?.includes(playerId);
  }

  // True when the server no longer lists us (e.g. we were offline longer than the grace period)
  private wasRemovedFromGame(room: GameRoomDTO): boolean {
    if (room.winner) return false;
    return !room.players.some(p => p.id === this.myPlayerId || p.username === this.currentUserName);
  }

  private removedHandled = false;
  private async handleRemovedFromGame() {
    if (this.removedHandled) return;
    this.removedHandled = true;
    this.wsService.unsubscribeRoom(this.roomId);
    const toast = await this.toastCtrl.create({
      message: 'You were disconnected for too long and removed from the game.',
      duration: 4000
    });
    await toast.present();
    this.router.navigate(['/home'], { state: { fromRoom: true } });
  }

  private applyState(state: GameRoomDTO): void {
    this.roomData = state;

    if(state.winner){
      this.winner = state.winner;
      // Backend puts the final scores (with winner bonus) in the room state at game end
      if (state.playerScores?.length) {
        this.pendingScores = this.rankScores(state.playerScores);
      }
      this.stopGameAndCelebrate();
    }

    this.players = state.players.map(p => {
      const isMe = p.id === this.myPlayerId || p.username === this.currentUserName;
      const handCount = p.handCount ?? (p.hand?.length ?? 0);
      return {
        ...p,
        hand: isMe ? (p.hand ?? []) : this.createCountArray(handCount).map(() => ({ back: true } as any)),
        handCount,
        isTurn: p.id === state.currentPlayerId,
      };
    });

    this.myPlayer = state.players.find(p => p.id === this.myPlayerId || p.username === this.currentUserName);
    this.myHand = this.myPlayer?.hand ?? [];

    this.activePlayer = state.players.find(p => p.id === state.currentPlayerId);

    this.drawPile = state.drawPile ?? [];
    this.discardPile = state.discardPile ?? [];
    this.drawPileCount = this.drawPile.length;
    this.discardPileCount = this.discardPile.length;
    this.topDiscardCard = this.discardPile[this.discardPileCount - 1];
    // --- UPDATED HAND LOGIC ---
    const rawHand = this.myPlayer?.hand ?? [];
    this.currentAara = state.currentAara;
    console.log("Top card from discard pile : ",this.topDiscardCard);

    this.isMyTurn = state.currentPlayerId === this.myPlayerId;
    // Calculate playability for each card based on the current Aara
    this.myHand = rawHand.map(card => {
      return {
        ...card,
        isPlayable: this.checkIfCardIsPlayable(card, state)
      };
    });
    if (state.turnTimeLeft !== undefined) this.timeLeft = state.turnTimeLeft;

    if (this.isMyTurn) {
      this.startTurnTimer();
      if (this.myHand.length === 1) this.startJaiJinendraTimer();
    } else {
      clearInterval(this.turnInterval);
      clearInterval(this.jjInterval);
    }

    this.mapOpponentsToSlots(state);
  }

  private mapOpponentsToSlots(state: GameRoomDTO): void {
    const players = state.players ?? [];
    if (!players.length || !this.currentUserName) {
      this.opponentsBySlot = {};
      return;
    }

    const youIndex = players.findIndex(p => p.username === this.currentUserName || p.id === this.myPlayerId);
    if (youIndex < 0) {
      this.opponentsBySlot = {};
      return;
    }

    const total = players.length;
    const getRel = (offset: number) => players[(youIndex + offset + total) % total];

    const right = getRel(1);
    const top = getRel(2);
    const left = getRel(3);

    const toSlot = (p?: PlayerDTO) => {
      if (!p) return undefined;
      if (p.username === this.currentUserName || p.id === this.myPlayerId) return undefined;
      const enriched = this.players.find(x => x.id === p.id) ?? {
        ...p,
        handCount: p.handCount ?? (p.hand?.length ?? 0),
        isTurn: p.id === state.currentPlayerId
      };
      return enriched;
    };

    const others = players.filter(p => p.username !== this.currentUserName && p.id !== this.myPlayerId);
    if (others.length === 1) {
      this.opponentsBySlot = { top: toSlot(others[0]) };
      return;
    }
    if (others.length === 2) {
      this.opponentsBySlot = { top: toSlot(top), right: toSlot(right) };
      return;
    }

    this.opponentsBySlot = {
      top: toSlot(top),
      right: toSlot(right),
      left: toSlot(left),
    };
  }


  // --- Actions ---
  async playCard(card: Card): Promise<void> {
    console.log("inside play card method : ",card," play of : ",this.currentUserName);
    if(card.type === "WILD" && card.dwar === "COLOR_CHANGE_ADD4" || card.dwar === "COLOR_CHANGE"){
        const alert = await this.alertCtrl.create({
          header: 'Choose Aara',
          message: 'Select the color you want to change to:',
          buttons: [
            {
              text: 'FIRST - BROWN',
              handler: () => this.confirmAara(card, 'FIRST')
            },
            {
              text: 'SECOND - GREEN',
              handler: () => this.confirmAara(card, 'SECOND')
            },
            {
              text: 'THIRD - BLUE',
              handler: () => this.confirmAara(card, 'THIRD')
            },
            {
              text: 'FOURTH - PINK',
              handler: () => this.confirmAara(card, 'FOURTH')
            },
            {
              text: 'FIFTH - PURPLE',
              handler: () => this.confirmAara(card, 'FIFTH')
            },
            {
              text: 'SIXTH - MUD_GREEN',
              handler: () => this.confirmAara(card, 'SIXTH')
            }
          ]
        });
        await alert.present();
        return; // stop here until user chooses
      }
    if (!this.isMyTurn || !card) return;
    this.cardJustPlayed = true; // Trigger discard animation
    this.wsService.playCard(this.roomId, this.myPlayerId, card);
    // Reset flag so next card can animate too
    setTimeout(() => { this.cardJustPlayed = false; }, 600);

    if (this.selectedCard === card) this.selectedCard = undefined;
  }
  private confirmAara(card: Card, chosenAara: string) {
    console.log('Chosen aara:', chosenAara);
    // attach chosen aara to card payload
    card.newAara = chosenAara;
    this.wsService.playCard(this.roomId, this.myPlayerId, card);
  }

  /**
   * Logic to determine if a card should glow based on current Aara and Discard pile
   */
  private checkIfCardIsPlayable(card: Card, state: GameRoomDTO): boolean {
    if (!this.isMyTurn) return false;
    if (!this.topDiscardCard) return true; // Can play anything if pile is empty

    const topCard = this.topDiscardCard;
    const currentRoomAara = state.currentAara.toUpperCase();

    const AARA_COLOR_MAP: { [key: string]: string } = {
      'FIRST': '#8d6e63',  // Brown
      'SECOND': '#4caf50', // Green
      'THIRD': '#2196f3',  // Blue
      'FOURTH': '#f06292', // Pink
      'FIFTH': '#9c27b0',  // Purple
      'SIXTH': '#546e7a'   // Mud Green
    };

    const currentAaraColor = AARA_COLOR_MAP[currentRoomAara];

    if (card.type === 'WILD') return true;
    const matchesAara = card.aara.toUpperCase() === currentRoomAara;
    const matchesDwar = card.dwar === topCard.dwar;
    return matchesAara || matchesDwar;
  }
  // Update drawCard method
  drawCard(): void {
    if (!this.isMyTurn || this.drawPileCount === 0) return;

    this.isDrawing = true; // Start animation
    this.wsService.drawCard(this.roomId, this.myPlayerId);

    // Hide the ghost card after animation finishes
    setTimeout(() => { this.isDrawing = false; }, 600);
  }

  jaiJinendra(): void {
    // GUARD: Stop if it's NOT my turn OR if I have too many cards
    if (!this.isMyTurn || this.myHand.length > 1) {
      console.log("Cannot say Jai Jinendra right now.");
      return;
    }
    this.hasSaidJJ = true;
    clearInterval(this.jjInterval);
    clearInterval(this.turnInterval);
    this.wsService.jaiJinendra(this.roomId, this.myPlayerId);
  }

  private stopGameAndCelebrate(): void {
    // Stop timers
    clearInterval(this.turnInterval);
    clearInterval(this.jjInterval);
    // Go to the winner page when scores arrive (or after 1.5s using room data)
    this.tryGoToWinner();
    if (!this.navigatedToWinner && !this.winnerFallbackTimer) {
      this.winnerFallbackTimer = setTimeout(() => this.tryGoToWinner(true), 1500);
    }
  }

  leaveRoom(): void {
    this.wsService.sendMessage(
      { roomId: this.roomId, playerId: this.myPlayerId },
      `/app/game/${this.roomId}/leave`
    );

    // ✅ Clean up all WebSocket subscriptions for this room
    this.wsService.unsubscribeRoom(this.roomId);

    this.router.navigate(['/home'], { state: { fromRoom: true } });
  }

  // --- Timers ---
  private startTurnTimer(): void {
    clearInterval(this.turnInterval);
    this.turnTimer = 30;
    this.turnInterval = setInterval(() => {
      this.turnTimer--;
      if (this.turnTimer <= 0) {
        clearInterval(this.turnInterval);
        this.wsService.autoPenaltyDraw(this.roomId, this.myPlayerId);
      }
    }, 1000);
  }

  private startJaiJinendraTimer(): void {
    clearInterval(this.jjInterval);
    if (this.myHand.length !== 1) return;
    this.jjTimer = 30;
    this.jjInterval = setInterval(() => {
      if(this.hasSaidJJ){    clearInterval(this.jjInterval); return;  }
      this.jjTimer--;
      if (this.jjTimer <= 0) {
        clearInterval(this.jjInterval);
        this.wsService.jjTimeoutPenalty(this.roomId, this.myPlayerId);
      }
    }, 1000);
  }

  // --- Template helpers ---
  trackByPlayerId(index: number, player: PlayerDTO): number {
    return player.id;
  }

  trackByIndex(index: number): number {
    return index;
  }

  trackByCard(index: number, card: Card): number {
    return (card as any)?.id ?? index;
  }

  createCountArray(count: number): any[] {
    const safeCount = (count && count > 0) ? Math.floor(count) : 0;
    return new Array(safeCount);
  }
}
