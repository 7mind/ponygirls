import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ExpressionHintTarget, ExpressionHintTarget_JsonCodec, ExpressionHintTarget_UEBACodec} from './ExpressionHintTarget.js'

export class ExpressionHintQuery implements BaboonGeneratedLatest {
    private readonly _target: ExpressionHintTarget;
    private readonly _expression: string;
    private readonly _caretUtf16: number;
    private readonly _limit: number;

    constructor(target: ExpressionHintTarget, expression: string, caretUtf16: number, limit: number) {
        this._target = target
        this._expression = expression
        this._caretUtf16 = caretUtf16
        this._limit = limit
    }

    public get target(): ExpressionHintTarget {
        return this._target;
    }
    public get expression(): string {
        return this._expression;
    }
    public get caretUtf16(): number {
        return this._caretUtf16;
    }
    public get limit(): number {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            target: this._target,
            expression: this._expression,
            caretUtf16: this._caretUtf16,
            limit: this._limit
        };
    }

    public with(overrides: {target?: ExpressionHintTarget; expression?: string; caretUtf16?: number; limit?: number}): ExpressionHintQuery {
        return new ExpressionHintQuery(
            'target' in overrides ? overrides.target! : this._target,
            'expression' in overrides ? overrides.expression! : this._expression,
            'caretUtf16' in overrides ? overrides.caretUtf16! : this._caretUtf16,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {target: ExpressionHintTarget; expression: string; caretUtf16: number; limit: number}): ExpressionHintQuery {
        return new ExpressionHintQuery(
            obj.target,
            obj.expression,
            obj.caretUtf16,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintQuery.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintQuery.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ExpressionHintQuery'
    public baboonTypeIdentifier() {
        return ExpressionHintQuery.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ExpressionHintQuery.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ExpressionHintQuery.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ExpressionHintQuery.BaboonMinReaderVersions
    }
    public static jsonCodec(): ExpressionHintQuery_JsonCodec {
        return ExpressionHintQuery_JsonCodec.instance
    }
    public static binCodec(): ExpressionHintQuery_UEBACodec {
        return ExpressionHintQuery_UEBACodec.instance
    }
}

export class ExpressionHintQuery_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHintQuery): unknown {
        if (this !== ExpressionHintQuery_JsonCodec.lazyInstance.value) {
          return ExpressionHintQuery_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "target": ExpressionHintTarget_JsonCodec.instance.encode(BaboonCodecContext.Default, value.target),
            "expression": value.expression,
            "caretUtf16": value.caretUtf16,
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ExpressionHintQuery {
        if (this !== ExpressionHintQuery_JsonCodec .lazyInstance.value) {
            return ExpressionHintQuery_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ExpressionHintQuery (
            ExpressionHintTarget_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["target"]),
            obj["expression"] as string,
            BaboonJsonDecode.i32(obj["caretUtf16"]),
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintQuery_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintQuery_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ExpressionHintQuery'
    public baboonTypeIdentifier() {
        return ExpressionHintQuery_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHintQuery_JsonCodec())
    public static get instance(): ExpressionHintQuery_JsonCodec {
        return ExpressionHintQuery_JsonCodec.lazyInstance.value
    }
}

export class ExpressionHintQuery_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHintQuery, writer: BaboonBinWriter): void {
        if (this !== ExpressionHintQuery_UEBACodec.lazyInstance.value) {
            ExpressionHintQuery_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ExpressionHintTarget_UEBACodec.instance.encode(ctx, value.target, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.expression);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.caretUtf16);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ExpressionHintTarget_UEBACodec.instance.encode(ctx, value.target, writer);
            BinTools.writeString(writer, value.expression);
            BinTools.writeI32(writer, value.caretUtf16);
            BinTools.writeI32(writer, value.limit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ExpressionHintQuery {
        if (this !== ExpressionHintQuery_UEBACodec .lazyInstance.value) {
            return ExpressionHintQuery_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const target = ExpressionHintTarget_UEBACodec.instance.decode(ctx, reader);
        const expression = BinTools.readString(reader);
        const caretUtf16 = BinTools.readI32(reader);
        const limit = BinTools.readI32(reader);
        return new ExpressionHintQuery(
            target,
            expression,
            caretUtf16,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintQuery_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintQuery_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ExpressionHintQuery'
    public baboonTypeIdentifier() {
        return ExpressionHintQuery_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHintQuery_UEBACodec())
    public static get instance(): ExpressionHintQuery_UEBACodec {
        return ExpressionHintQuery_UEBACodec.lazyInstance.value
    }
}