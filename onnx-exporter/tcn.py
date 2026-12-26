from __future__ import annotations

import torch
from torch import nn


class Block(nn.Module):
    def __init__(self, in_ch: int, out_ch: int, kernel_size: int, dilation: int, dropout: float) -> None:
        super().__init__()
        padding = (kernel_size - 1) * dilation // 2
        self.net = nn.Sequential(
            nn.Conv1d(in_ch, out_ch, kernel_size, padding=padding, dilation=dilation),
            nn.BatchNorm1d(out_ch),
            nn.ReLU(),
            nn.Dropout(dropout),
        )
        self.skip = nn.Conv1d(in_ch, out_ch, 1) if in_ch != out_ch else nn.Identity()

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        y = self.net(x)
        if y.size(-1) != x.size(-1):
            min_len = min(y.size(-1), x.size(-1))
            y = y[..., :min_len]
            x = x[..., :min_len]
        return torch.relu(y + self.skip(x))


class Model(nn.Module):
    def __init__(
        self,
        input_size: int = 1,
        channels: list[int] | None = None,
        kernel_size: int = 3,
        dropout: float = 0.30,
        input_stride: int = 8,
        num_classes: int = 2,
    ) -> None:
        super().__init__()
        self.input_stride = max(1, int(input_stride))
        channels = channels or [8, 16]
        layers = []
        in_ch = input_size
        for idx, out_ch in enumerate(channels):
            layers.append(Block(in_ch, out_ch, kernel_size, 2**idx, dropout))
            in_ch = out_ch
        self.net = nn.Sequential(*layers)
        self.head = nn.Sequential(nn.Dropout(dropout), nn.Linear(channels[-1], num_classes))

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        x = x[:, :: self.input_stride, :].transpose(1, 2)
        feat = self.net(x).mean(dim=-1)
        return self.head(feat)
