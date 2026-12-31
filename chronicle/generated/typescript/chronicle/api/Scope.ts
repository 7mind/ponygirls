import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Scope {
    Ingest = "Ingest",
    Read = "Read",
    Raw = "Raw"
}

export const Scope_values: ReadonlyArray<Scope> = [
    Scope.Ingest,
    Scope.Read,
    Scope.Raw
] as const;

export function Scope_parse(s: string): Scope {
    const found = Scope_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Scope variant: " + s);
    }
    return found;
}

export class Scope_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Scope): unknown {
        if (this !== Scope_JsonCodec.lazyInstance.value) {
          return Scope_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Scope {
        if (this !== Scope_JsonCodec .lazyInstance.value) {
            return Scope_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Scope_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Scope_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Scope_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Scope'
    public baboonTypeIdentifier() {
        return Scope_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Scope_JsonCodec())
    public static get instance(): Scope_JsonCodec {
        return Scope_JsonCodec.lazyInstance.value
    }
}

export class Scope_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Scope, writer: BaboonBinWriter): void {
        if (this !== Scope_UEBACodec.lazyInstance.value) {
            Scope_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Ingest": BinTools.writeByte(writer, 0); break;
                case "Read": BinTools.writeByte(writer, 1); break;
                case "Raw": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Scope {
        if (this !== Scope_UEBACodec .lazyInstance.value) {
            return Scope_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Ingest" as Scope;
                case 1: return "Read" as Scope;
                case 2: return "Raw" as Scope;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Scope_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Scope_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Scope'
    public baboonTypeIdentifier() {
        return Scope_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Scope_UEBACodec())
    public static get instance(): Scope_UEBACodec {
        return Scope_UEBACodec.lazyInstance.value
    }
}