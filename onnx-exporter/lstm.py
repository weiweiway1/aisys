from __future__ import annotations

import torch
from torch import nn


class Model(nn.Module):
    def __init__(
        self,
        input_size: int = 1,
        hidden_size: int = 24,
        num_layers: int = 1,
        dropout: float = 0.25,
        input_stride: int = 8,
        num_classes: int = 2,
    ) -> None:
        super().__init__()
        self.input_stride = max(1, int(input_stride))
        self.rnn = nn.LSTM(
            input_size=input_size,
            hidden_size=hidden_size,
            num_layers=num_layers,
            dropout=dropout if num_layers > 1 else 0.0,
            batch_first=True,
            bidirectional=False,
        )
        self.head = nn.Sequential(
            nn.LayerNorm(hidden_size * 2),
            nn.Dropout(dropout),
            nn.Linear(hidden_size * 2, num_classes),
        )

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        x = x[:, :: self.input_stride, :]
        out, _ = self.rnn(x)
        feat = torch.cat([out[:, -1, :], out.mean(dim=1)], dim=1)
        return self.head(feat)
