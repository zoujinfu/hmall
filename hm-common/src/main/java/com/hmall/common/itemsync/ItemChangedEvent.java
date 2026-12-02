package com.hmall.common.itemsync;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public class ItemChangedEvent {
    private final Long itemId;
    private final ItemChange.Kind kind;
}