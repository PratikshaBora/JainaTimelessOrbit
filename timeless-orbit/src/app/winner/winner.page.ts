import { Component, OnInit, OnDestroy } from '@angular/core';
import { Router } from '@angular/router';
import confetti from 'canvas-confetti';
import { WebsocketService } from '../services/websocket.service';

@Component({
  selector: 'app-winner',
  templateUrl: './winner.page.html',
  styleUrls: ['./winner.page.scss'],
  standalone: false
})
export class WinnerPage implements OnInit, OnDestroy {
  scores: any[] = [];
  winner: any;
  endRoomTimer: any;
  roomId!: number;
  myPlayerId?: number;

  constructor(private router: Router, private wsService: WebsocketService) {}

  ngOnInit() {
    // getCurrentNavigation() is often null by the time ngOnInit runs, so fall back to
    // history.state and then sessionStorage (also survives a page refresh)
    const nav = this.router.getCurrentNavigation();
    let state: { scores?: any[]; roomId?: number; myPlayerId?: number } | undefined =
      (nav?.extras?.state as any) ?? history.state;

    if (!state?.scores) {
      try {
        state = JSON.parse(sessionStorage.getItem('winnerData') || 'null') ?? undefined;
      } catch {
        state = undefined;
      }
    }

    if (state?.scores?.length) {
      this.scores = state.scores;
      this.winner = this.scores[0];
      this.roomId = state.roomId as number;
      this.myPlayerId = state.myPlayerId;
    } else {
      // Nothing to show, go back instead of an empty page
      this.router.navigate(['/home']);
      return;
    }

    // 🎉 Fire confetti when winner page loads
    confetti({
      particleCount: 150,
      spread: 70,
      origin: { y: 0.6 }
    });

    // ⏳ Auto-end room after 3 minutes
    this.endRoomTimer = setTimeout(() => {
      this.endRoom();
    }, 3 * 60 * 1000);
  }

  isMe(s: any): boolean {
    return this.myPlayerId != null && s.playerId === this.myPlayerId;
  }

  // e.g. "5 + 2 + 2 = 9"
  sumText(s: any): string {
    const values = (s.cards ?? []).map((c: any) => c.pointValue);
    return values.join(' + ') + ' = ' + values.reduce((a: number, b: number) => a + b, 0);
  }

  leaveRoom() {
    clearTimeout(this.endRoomTimer);
    // ✅ Unsubscribe all room subscriptions
    this.wsService.unsubscribeRoom(this.roomId);
    this.router.navigate(['/home'], { state: { fromWinner: true } });
  }

  endRoom() {
    clearTimeout(this.endRoomTimer);
    // ✅ Unsubscribe all room subscriptions
    this.wsService.unsubscribeRoom(this.roomId);
    this.router.navigate(['/home'], { state: { fromWinner: true } });
  }

  ngOnDestroy() {
    clearTimeout(this.endRoomTimer);
    if (this.roomId) {
      // ✅ Ensure cleanup of all subscriptions
      this.wsService.unsubscribeRoom(this.roomId);
    }
  }
}
