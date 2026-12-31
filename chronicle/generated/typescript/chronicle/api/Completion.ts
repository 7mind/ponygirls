import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Completion {
    Quiescent = "Quiescent",
    Closed = "Closed"
}

export const Completion_values: ReadonlyArray<Completion> = [
    Completion.Quiescent,
    Completion.Closed
] as const;

export function Completion_parse(s: string): Completion {
    const found = Completion_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Completion variant: " + s);
    }
    return found;
}

export class Completion_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Completion): unknown {
        if (this !== Completion_JsonCodec.lazyInstance.value) {
          return Completion_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Completion {
        if (this !== Completion_JsonCodec .lazyInstance.value) {
            return Completion_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Completion_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Completion_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Completion_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Completion'
    public baboonTypeIdentifier() {
        return Completion_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Completion_JsonCodec())
    public static get instance(): Completion_JsonCodec {
        return Completion_JsonCodec.lazyInstance.value
    }
}

export class Completion_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Completion, writer: BaboonBinWriter): void {
        if (this !== Completion_UEBACodec.lazyInstance.value) {
            Completion_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Quiescent": BinTools.writeByte(writer, 0); break;
                case "Closed": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Completion {
        if (this !== Completion_UEBACodec .lazyInstance.value) {
            return Completion_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Quiescent" as Completion;
                case 1: return "Closed" as Completion;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Completion_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Completion_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Completion'
    public baboonTypeIdentifier() {
        return Completion_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Completion_UEBACodec())
    public static get instance(): Completion_UEBACodec {
        return Completion_UEBACodec.lazyInstance.value
    }
}