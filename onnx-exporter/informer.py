from __future__ import annotations

import math

import torch
from torch import nn


class PositionalEncoding(nn.Module):
    def __init__(self, d_model: int, max_len: int = 512) -> None:
        super().__init__()
        pos = torch.arange(max_len, dtype=torch.float32).unsqueeze(1)
        div = torch.exp(torch.arange(0, d_model, 2, dtype=torch.float32) * (-math.log(10000.0) / d_model))
        pe = torch.zeros(max_len, d_model)
        pe[:, 0::2] = torch.sin(pos * div)
        pe[:, 1::2] = torch.cos(pos * div[: pe[:, 1::2].shape[1]])
        self.register_buffer("pe", pe.unsqueeze(0), persistent=False)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        return x + self.pe[:, : x.size(1)]


class Model(nn.Module):
    def __init__(
        self,
        input_size: int = 1,
        d_model: int = 16,
        n_heads: int = 4,
        encoder_layers: int = 1,
        dim_feedforward: int = 32,
        dropout: float = 0.30,
        distil_stride: int = 16,
        num_classes: int = 2,
    ) -> None:
        super().__init__()
        self.embed = nn.Linear(input_size, d_model)
        self.distil = nn.Sequential(
            nn.Conv1d(d_model, d_model, kernel_size=5, padding=2, stride=distil_stride),
            nn.ELU(),
        )
        self.pos = PositionalEncoding(d_model)
        layer = nn.TransformerEncoderLayer(
            d_model=d_model,
            nhead=n_heads,
            dim_feedforward=dim_feedforward,
            dropout=dropout,
            batch_first=True,
            activation="gelu",
            norm_first=True,
        )
        self.encoder = nn.TransformerEncoder(layer, encoder_layers)
        self.head = nn.Sequential(nn.LayerNorm(d_model), nn.Dropout(dropout), nn.Linear(d_model, num_classes))

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        x = self.embed(x)
        x = self.distil(x.transpose(1, 2)).transpose(1, 2)
        x = self.pos(x)
        x = self.encoder(x)
        return self.head(x.mean(dim=1))
