import { Injectable } from '@angular/core';
import { Client, IMessage, StompSubscription } from '@stomp/stompjs';
import { BehaviorSubject, Observable, Subject } from 'rxjs';
import { MessagePayload } from '../models/message-payload';
import { GameRoomDTO, Card } from '../models/game.models';
import SockJS from 'sockjs-client';

@Injectable({ providedIn: 'root' })
export class WebsocketService {
  private stompClient!: Client;
  private connected = false;

  // Subjects / Observables
  private playerJoinedSubject = new BehaviorSubject<MessagePayload | null>(null);
  playerJoined$ = this.playerJoinedSubject.asObservable();

  private playersSubject = new BehaviorSubject<MessagePayload[]>([]);
  players$ = this.playersSubject.asObservable();

  private roomsSubject = new BehaviorSubject<any[]>([]);
  rooms$ = this.roomsSubject.asObservable();

  private scoreboardSubject = new BehaviorSubject<{ roomId: number; scores: any[] } | null>(null);
  scoreboard$ = this.scoreboardSubject.asObservable();

  private gameRoomUpdates$ = new BehaviorSubject<GameRoomDTO | null>(null);
  private messageSubject = new BehaviorSubject<string | null>(null);
  messageSubject$ = this.messageSubject.asObservable();

  // Popup events (skip, reverse, penalty, Jai Jinendra...). A plain Subject, so nothing old is replayed.
  private roomEventSubject = new Subject<any>();
  roomEvents$ = this.roomEventSubject.asObservable();

  private endRoomSubject = new BehaviorSubject<string | null>(null);
  endRoom$ = this.endRoomSubject.asObservable();

  private subscriptions: { [key: string]: StompSubscription } = {};
  // How to re-create each room subscription after an automatic reconnect (STOMP forgets them)
  private resubscribers: { [key: string]: () => void } = {};
  // Which player/room this connection represents, re-sent after every reconnect
  private registration: { roomId: number; playerId: number } | null = null;

  constructor() {
    // DEV HELPER (remove before release): in the browser console run dropConnection(20)
    // to simulate a network drop of 20 seconds for this tab.
    (window as any).dropConnection = (seconds?: number) => this.simulateNetworkDrop(seconds);
  }

  // Connection setup
  connect(callback: (() => void) | null = null) {
    if (this.connected) {
      callback?.();
      return;
    }

    this.stompClient = new Client({
      webSocketFactory: () => new SockJS('http://localhost:8080/ws'),
      // webSocketFactory: () => new SockJS('/ws'),
      reconnectDelay: 5000,
      debug: (msg) => console.log(msg),
    });

    this.stompClient.onConnect = () => {
      console.log('Connected to WebSocket');
      this.connected = true;

      // Lobby + global topics
      this.stompClient.subscribe('/topic/playerJoined', (message) => {
        const player: MessagePayload = JSON.parse(message.body);
        this.playerJoinedSubject.next(player);
      });

      this.stompClient.subscribe('/topic/lobby', (message: IMessage) => {
        const backendPlayers = JSON.parse(message.body) as any[];
        const mappedPlayers: MessagePayload[] = backendPlayers.map((p) => ({
          id: Number(p.id),
          username: p.username,
          mobile_number: p.mobile_number,
          points: p.points,
          roomId: p.roomId,
        }));
        this.playersSubject.next(mappedPlayers);
      });

      this.stompClient.subscribe('/topic/rooms', (message: IMessage) => {
        const room = JSON.parse(message.body);
        console.log('Room created:', room);
        this.roomsSubject.next([...this.roomsSubject.value, room]);
      });

      // After an automatic reconnect STOMP has forgotten the room subscriptions: restore them
      // and tell the server who we are, so it stops waiting for us.
      Object.values(this.resubscribers).forEach((resubscribe) => resubscribe());
      if (this.registration) {
        this.sendRegistration();
      }

      callback?.();
    };

    this.stompClient.activate();
  }

  // Room-specific subscriptions
  subscribeToGameRoom(roomId: number) {
    const sub = this.stompClient?.subscribe(`/topic/game/${roomId}`, (message: IMessage) => {
      const update: GameRoomDTO = JSON.parse(message.body);
      console.log(`GameRoom ${roomId} update:`, update);
      this.gameRoomUpdates$.next(update);
    });
    if (sub) this.subscriptions[`game-${roomId}`] = sub;
    this.resubscribers[`game-${roomId}`] = () => this.subscribeToGameRoom(roomId);
  }

  subscribeToJaiJinendra(roomId: number) {
    const sub = this.stompClient?.subscribe(`/topic/game/${roomId}/jaiJinendra`, (message: IMessage) => {
      const data = message.body;
      console.log(`GameRoom ${roomId} message:`, data);
      this.messageSubject.next(data);
    });
    if (sub) this.subscriptions[`jai-${roomId}`] = sub;
    this.resubscribers[`jai-${roomId}`] = () => this.subscribeToJaiJinendra(roomId);
  }

  subscribeToScoreboard(roomId: number) {
    const sub = this.stompClient?.subscribe(`/topic/game/${roomId}/scoreboard`, (message: IMessage) => {
      const scores = JSON.parse(message.body);
      console.log(`Scoreboard update for room ${roomId}:`, scores);
      this.scoreboardSubject.next({ roomId, scores });
    });
    if (sub) this.subscriptions[`scoreboard-${roomId}`] = sub;
    this.resubscribers[`scoreboard-${roomId}`] = () => this.subscribeToScoreboard(roomId);
  }

  getGameRoomUpdates(): Observable<GameRoomDTO | null> {
    return this.gameRoomUpdates$.asObservable();
  }

  subscribeToRoomEvents(roomId: number) {
    const sub = this.stompClient?.subscribe(`/topic/game/${roomId}/events`, (message: IMessage) => {
      this.roomEventSubject.next(JSON.parse(message.body));
    });
    if (sub) this.subscriptions[`events-${roomId}`] = sub;
    this.resubscribers[`events-${roomId}`] = () => this.subscribeToRoomEvents(roomId);
  }

  subscribeToEndRoom(roomId: number) {
    const sub = this.stompClient?.subscribe(`/topic/game/${roomId}/end`, (message: IMessage) => {
      console.log('End room broadcast:', message.body);
      this.endRoomSubject.next(message.body);
    });
    if (sub) this.subscriptions[`end-${roomId}`] = sub;
    this.resubscribers[`end-${roomId}`] = () => this.subscribeToEndRoom(roomId);
  }

  unsubscribeRoom(roomId: number) {
    const keys = [`game-${roomId}`, `jai-${roomId}`, `scoreboard-${roomId}`, `end-${roomId}`, `events-${roomId}`];
    if (this.registration?.roomId === roomId) {
      this.registration = null;
    }
    keys.forEach((key) => {
      delete this.resubscribers[key];
      if (this.subscriptions[key]) {
        this.subscriptions[key].unsubscribe();
        delete this.subscriptions[key];
        console.log(`Unsubscribed from ${key}`);
      }
    });
  }

  // Tell the server "this connection is player X in room Y" (also after every reconnect)
  registerInRoom(roomId: number, playerId: number) {
    this.registration = { roomId, playerId };
    this.sendRegistration();
  }

  private sendRegistration() {
    if (!this.registration) return;
    const { roomId, playerId } = this.registration;
    this.publish(`/app/game/${roomId}/register`, { roomId, playerId });
  }

  // Publish only when connected, so a dropped connection doesn't throw errors from timers
  private publish(destination: string, body: any) {
    if (this.stompClient?.connected) {
      this.stompClient.publish({ destination, body: JSON.stringify(body) });
    } else {
      console.warn('Offline, message not sent to', destination);
    }
  }

  // DEV HELPER: closes the socket without a clean disconnect and delays the automatic reconnect
  simulateNetworkDrop(seconds = 10) {
    if (!this.stompClient) return;
    console.warn(`Simulating a network drop for ${seconds}s`);
    this.stompClient.reconnectDelay = seconds * 1000;
    (this.stompClient as any).webSocket?.close();
    setTimeout(() => { this.stompClient.reconnectDelay = 5000; }, 2000);
  }

  disconnect() {
    this.registration = null;
    if (this.stompClient) {
      this.stompClient.deactivate();
      this.connected = false;
    }
  }

  // Publish
  sendMessage(message: any, destination: string = '/app/game'): void {
    if (this.stompClient?.connected) {
      this.stompClient.publish({
        destination,
        body: JSON.stringify(message),
      });
    } else {
      console.error('WebSocket not connected, cannot send message');
    }
  }

  // Generic subscribe helper
  subscribe(destination: string, callback: (msg: any) => void): StompSubscription | undefined {
    return this.stompClient?.subscribe(destination, callback);
  }

  subscribeToRoom(callback: (room: GameRoomDTO) => void) {
    return this.stompClient?.subscribe(`/user/queue/room`, (message) => {
      const room: GameRoomDTO = JSON.parse(message.body);
      callback(room);
    });
  }

  // Lobby actions
  joinLobby(player: MessagePayload) {
    console.log('Publishing JOIN_LOBBY for', player);
    if (this.stompClient?.connected) {
      this.stompClient.publish({
        destination: '/app/join',
        body: JSON.stringify(player),
      });
    } else {
      console.warn('STOMP not connected yet, cannot publish join');
    }
  }
  rejoinRoom(request: { roomId: number; username: string; mobileNumber: string }) {
    this.stompClient.publish({ destination: '/app/rejoin'});
  }

  requestLobbyStatus() {
    this.stompClient?.publish({ destination: '/app/lobby/status' });
  }

  // Game actions
  playCard(roomId: number, playerId: number, card: Card) {
    this.publish(`/app/game/${roomId}/play`, { roomId, playerId, card });
  }

  drawCard(roomId: number, playerId: number) {
    this.publish(`/app/game/${roomId}/draw`, { roomId, playerId });
  }

  jaiJinendra(roomId: number, playerId: number) {
    this.publish(`/app/game/${roomId}/jaiJinendra`, { roomId, playerId });
  }

  autoPenaltyDraw(roomId: number, playerId: number) {
    this.publish(`/app/game/${roomId}/autoPenaltyDraw`, { roomId, playerId });
  }

  jjTimeoutPenalty(roomId: number, playerId: number) {
    this.publish(`/app/game/${roomId}/jjTimeoutPenalty`, { roomId, playerId });
  }
}
