import { Component, Input, OnInit } from '@angular/core';
import { WebsocketService } from '../services/websocket.service';

@Component({
  selector: 'app-scoreboard',
  templateUrl: './scoreboard.component.html',
  styleUrls: ['./scoreboard.component.scss'],
  standalone: false
})
export class ScoreboardComponent implements OnInit {

  @Input() scores: any[] = [];   // ✅ external scores
  @Input() title: string = 'Scoreboard'; // ✅ dynamic title
  @Input() showRanks: boolean = false;   // ✅ toggle ranks

  constructor(private wsService: WebsocketService) { }

  ngOnInit() {
    // If no scores passed in, subscribe to live updates (for lobby)
    if (!this.scores || this.scores.length === 0) {
      this.wsService.scoreboard$.subscribe((data) => {
        if (data && data.scores) {
          this.scores = data.scores;   // ✅ use scores array
        } else {
          this.scores = [];            // ✅ handle null case
        }
      });
    }
  }

  getRank(playerId: number): number {
    return this.scores.findIndex(p => p.id === playerId) + 1;
  }
}
