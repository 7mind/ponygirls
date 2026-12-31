import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ExpressionHint, ExpressionHint_JsonCodec, ExpressionHint_UEBACodec} from './ExpressionHint.js'

export class ExpressionHintsResult implements BaboonGeneratedLatest {
    private readonly _queryHash: string;
    private readonly _observedAt: string;
    private readonly _replaceStartUtf16: number;
    private readonly _replaceEndUtf16: number;
    private readonly _hints: Array<ExpressionHint>;
    private readonly _truncated: boolean;

    constructor(queryHash: string, observedAt: string, replaceStartUtf16: number, replaceEndUtf16: number, hints: Array<ExpressionHint>, truncated: boolean) {
        this._queryHash = queryHash
        this._observedAt = observedAt
        this._replaceStartUtf16 = replaceStartUtf16
        this._replaceEndUtf16 = replaceEndUtf16
        this._hints = hints
        this._truncated = truncated
    }

    public get queryHash(): string {
        return this._queryHash;
    }
    public get observedAt(): string {
        return this._observedAt;
    }
    public get replaceStartUtf16(): number {
        return this._replaceStartUtf16;
    }
    public get replaceEndUtf16(): number {
        return this._replaceEndUtf16;
    }
    public get hints(): Array<ExpressionHint> {
        return this._hints;
    }
    public get truncated(): boolean {
        return this._truncated;
    }

    public toJSON(): Record<string, unknown> {
        return {
            queryHash: this._queryHash,
            observedAt: this._observedAt,
            replaceStartUtf16: this._replaceStartUtf16,
            replaceEndUtf16: this._replaceEndUtf16,
            hints: this._hints,
            truncated: this._truncated
        };
    }

    public with(overrides: {queryHash?: string; observedAt?: string; replaceStartUtf16?: number; replaceEndUtf16?: number; hints?: Array<ExpressionHint>; truncated?: boolean}): ExpressionHintsResult {
        return new ExpressionHintsResult(
            'queryHash' in overrides ? overrides.queryHash! : this._queryHash,
            'observedAt' in overrides ? overrides.observedAt! : this._observedAt,
            'replaceStartUtf16' in overrides ? overrides.replaceStartUtf16! : this._replaceStartUtf16,
            'replaceEndUtf16' in overrides ? overrides.replaceEndUtf16! : this._replaceEndUtf16,
            'hints' in overrides ? overrides.hints! : this._hints,
            'truncated' in overrides ? overrides.truncated! : this._truncated
        );
    }

    public static fromPlain(obj: {queryHash: string; observedAt: string; replaceStartUtf16: number; replaceEndUtf16: number; hints: Array<ExpressionHint>; truncated: boolean}): ExpressionHintsResult {
        return new ExpressionHintsResult(
            obj.queryHash,
            obj.observedAt,
            obj.replaceStartUtf16,
            obj.replaceEndUtf16,
            obj.hints,
            obj.truncated
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintsResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintsResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ExpressionHintsResult'
    public baboonTypeIdentifier() {
        return ExpressionHintsResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ExpressionHintsResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ExpressionHintsResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ExpressionHintsResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): ExpressionHintsResult_JsonCodec {
        return ExpressionHintsResult_JsonCodec.instance
    }
    public static binCodec(): ExpressionHintsResult_UEBACodec {
        return ExpressionHintsResult_UEBACodec.instance
    }
}

export class ExpressionHintsResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHintsResult): unknown {
        if (this !== ExpressionHintsResult_JsonCodec.lazyInstance.value) {
          return ExpressionHintsResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "queryHash": value.queryHash,
            "observedAt": value.observedAt,
            "replaceStartUtf16": value.replaceStartUtf16,
            "replaceEndUtf16": value.replaceEndUtf16,
            "hints": Array.from(value.hints).map(item => ExpressionHint_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "truncated": value.truncated,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ExpressionHintsResult {
        if (this !== ExpressionHintsResult_JsonCodec .lazyInstance.value) {
            return ExpressionHintsResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ExpressionHintsResult (
            obj["queryHash"] as string,
            obj["observedAt"] as string,
            BaboonJsonDecode.i32(obj["replaceStartUtf16"]),
            BaboonJsonDecode.i32(obj["replaceEndUtf16"]),
            (obj["hints"] as unknown[]).map(item => ExpressionHint_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["truncated"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintsResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintsResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ExpressionHintsResult'
    public baboonTypeIdentifier() {
        return ExpressionHintsResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHintsResult_JsonCodec())
    public static get instance(): ExpressionHintsResult_JsonCodec {
        return ExpressionHintsResult_JsonCodec.lazyInstance.value
    }
}

export class ExpressionHintsResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ExpressionHintsResult, writer: BaboonBinWriter): void {
        if (this !== ExpressionHintsResult_UEBACodec.lazyInstance.value) {
            ExpressionHintsResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.queryHash);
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
                BinTools.writeString(buffer, value.observedAt);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.replaceStartUtf16);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.replaceEndUtf16);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.hints).length);
            for (const item of value.hints) {
                ExpressionHint_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.truncated);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.queryHash);
            BinTools.writeString(writer, value.observedAt);
            BinTools.writeI32(writer, value.replaceStartUtf16);
            BinTools.writeI32(writer, value.replaceEndUtf16);
            BinTools.writeI32(writer, Array.from(value.hints).length);
            for (const item of value.hints) {
                ExpressionHint_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeBool(writer, value.truncated);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ExpressionHintsResult {
        if (this !== ExpressionHintsResult_UEBACodec .lazyInstance.value) {
            return ExpressionHintsResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const queryHash = BinTools.readString(reader);
        const observedAt = BinTools.readString(reader);
        const replaceStartUtf16 = BinTools.readI32(reader);
        const replaceEndUtf16 = BinTools.readI32(reader);
        const hints = Array.from({ length: BinTools.readCount(reader) }, () => ExpressionHint_UEBACodec.instance.decode(ctx, reader));
        const truncated = BinTools.readBool(reader);
        return new ExpressionHintsResult(
            queryHash,
            observedAt,
            replaceStartUtf16,
            replaceEndUtf16,
            hints,
            truncated,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ExpressionHintsResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ExpressionHintsResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ExpressionHintsResult'
    public baboonTypeIdentifier() {
        return ExpressionHintsResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ExpressionHintsResult_UEBACodec())
    public static get instance(): ExpressionHintsResult_UEBACodec {
        return ExpressionHintsResult_UEBACodec.lazyInstance.value
    }
}