import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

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

export class ItemStatus_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ItemStatus, writer: BaboonBinWriter): void {
        if (this !== ItemStatus_UEBACodec.lazyInstance.value) {
            ItemStatus_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Pending": BinTools.writeByte(writer, 0); break;
                case "Blocked": BinTools.writeByte(writer, 1); break;
                case "Answered": BinTools.writeByte(writer, 2); break;
                case "Done": BinTools.writeByte(writer, 3); break;
                case "Dismissed": BinTools.writeByte(writer, 4); break;
                case "Asked": BinTools.writeByte(writer, 5); break;
                case "Unread": BinTools.writeByte(writer, 6); break;
                case "Viewed": BinTools.writeByte(writer, 7); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ItemStatus {
        if (this !== ItemStatus_UEBACodec .lazyInstance.value) {
            return ItemStatus_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Pending" as ItemStatus;
                case 1: return "Blocked" as ItemStatus;
                case 2: return "Answered" as ItemStatus;
                case 3: return "Done" as ItemStatus;
                case 4: return "Dismissed" as ItemStatus;
                case 5: return "Asked" as ItemStatus;
                case 6: return "Unread" as ItemStatus;
                case 7: return "Viewed" as ItemStatus;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ItemStatus_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return ItemStatus_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#ItemStatus'
    public baboonTypeIdentifier() {
        return ItemStatus_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ItemStatus_UEBACodec())
    public static get instance(): ItemStatus_UEBACodec {
        return ItemStatus_UEBACodec.lazyInstance.value
    }
}