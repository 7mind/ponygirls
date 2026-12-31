import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ExpressionHintKind {
    Field = "Field",
    Value = "Value",
    Operator = "Operator"
}

export const ExpressionHintKind_values: ReadonlyArray<ExpressionHintKind> = [
    ExpressionHintKind.Field,
    ExpressionHintKind.Value,
    ExpressionHintKind.Operator
] as const;

export function ExpressionHintKind_parse(s: string): ExpressionHintKind {
    const found = ExpressionHintKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ExpressionHintKind variant: " + s);
    }
    return found;
}

export class ExpressionHintKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHintKind): unknown {
        if (this !== ExpressionHintKind_JsonCodec.lazyInstance.value) {
          return ExpressionHintKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ExpressionHintKind {
        if (this !== ExpressionHintKind_JsonCodec .lazyInstance.value) {
            return ExpressionHintKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ExpressionHintKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ExpressionHintKind'
    public baboonTypeIdentifier() {
        return ExpressionHintKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHintKind_JsonCodec())
    public static get instance(): ExpressionHintKind_JsonCodec {
        return ExpressionHintKind_JsonCodec.lazyInstance.value
    }
}

export class ExpressionHintKind_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHintKind, writer: BaboonBinWriter): void {
        if (this !== ExpressionHintKind_UEBACodec.lazyInstance.value) {
            ExpressionHintKind_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Field": BinTools.writeByte(writer, 0); break;
                case "Value": BinTools.writeByte(writer, 1); break;
                case "Operator": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ExpressionHintKind {
        if (this !== ExpressionHintKind_UEBACodec .lazyInstance.value) {
            return ExpressionHintKind_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Field" as ExpressionHintKind;
                case 1: return "Value" as ExpressionHintKind;
                case 2: return "Operator" as ExpressionHintKind;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintKind_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintKind_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ExpressionHintKind'
    public baboonTypeIdentifier() {
        return ExpressionHintKind_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHintKind_UEBACodec())
    public static get instance(): ExpressionHintKind_UEBACodec {
        return ExpressionHintKind_UEBACodec.lazyInstance.value
    }
}