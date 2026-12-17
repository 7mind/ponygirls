import {BaboonCodecContext, BaboonDecoderFailure, Lazy} from '../../BaboonSharedRuntime.js'

export enum ItemStatus {
    Pending = "Pending",
    Blocked = "Blocked",
    Answered = "Answered",
    Done = "Done",
    Dismissed = "Dismissed",
    Asked = "Asked",
    Unread = "Unread",
    Viewed = "Viewed"
}

export const ItemStatus_values: ReadonlyArray<ItemStatus> = [
    ItemStatus.Pending,
    ItemStatus.Blocked,
    ItemStatus.Answered,
    ItemStatus.Done,
    ItemStatus.Dismissed,
    ItemStatus.Asked,
    ItemStatus.Unread,
    ItemStatus.Viewed
] as const;

export function ItemStatus_parse(s: string): ItemStatus {
    const found = ItemStatus_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ItemStatus variant: " + s);
    }
    return found;
}

export class ItemStatus_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ItemStatus): unknown {
        if (this !== ItemStatus_JsonCodec.lazyInstance.value) {
          return ItemStatus_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ItemStatus {
        if (this !== ItemStatus_JsonCodec .lazyInstance.value) {
            return ItemStatus_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ItemStatus_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ItemStatus_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ItemStatus_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#ItemStatus'
    public baboonTypeIdentifier() {
        return ItemStatus_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ItemStatus_JsonCodec())
    public static get instance(): ItemStatus_JsonCodec {
        return ItemStatus_JsonCodec.lazyInstance.value
    }
}