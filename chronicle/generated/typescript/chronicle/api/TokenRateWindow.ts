import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class TokenRateWindow implements BaboonGeneratedLatest {
    private readonly _knownTokens: bigint;
    private readonly _reportedCalls: bigint;
    private readonly _unknownCalls: bigint;
    private readonly _tokensPerSecond: number | undefined;
    private readonly _sampleAgeMillis: bigint | undefined;

    constructor(knownTokens: bigint, reportedCalls: bigint, unknownCalls: bigint, tokensPerSecond: number | undefined, sampleAgeMillis: bigint | undefined) {
        this._knownTokens = knownTokens
        this._reportedCalls = reportedCalls
        this._unknownCalls = unknownCalls
        this._tokensPerSecond = tokensPerSecond
        this._sampleAgeMillis = sampleAgeMillis
    }

    public get knownTokens(): bigint {
        return this._knownTokens;
    }
    public get reportedCalls(): bigint {
        return this._reportedCalls;
    }
    public get unknownCalls(): bigint {
        return this._unknownCalls;
    }
    public get tokensPerSecond(): number | undefined {
        return this._tokensPerSecond;
    }
    public get sampleAgeMillis(): bigint | undefined {
        return this._sampleAgeMillis;
    }

    public toJSON(): Record<string, unknown> {
        return {
            knownTokens: this._knownTokens,
            reportedCalls: this._reportedCalls,
            unknownCalls: this._unknownCalls,
            tokensPerSecond: this._tokensPerSecond !== undefined ? this._tokensPerSecond : undefined,
            sampleAgeMillis: this._sampleAgeMillis !== undefined ? this._sampleAgeMillis : undefined
        };
    }

    public with(overrides: {knownTokens?: bigint; reportedCalls?: bigint; unknownCalls?: bigint; tokensPerSecond?: number | undefined; sampleAgeMillis?: bigint | undefined}): TokenRateWindow {
        return new TokenRateWindow(
            'knownTokens' in overrides ? overrides.knownTokens! : this._knownTokens,
            'reportedCalls' in overrides ? overrides.reportedCalls! : this._reportedCalls,
            'unknownCalls' in overrides ? overrides.unknownCalls! : this._unknownCalls,
            'tokensPerSecond' in overrides ? overrides.tokensPerSecond! : this._tokensPerSecond,
            'sampleAgeMillis' in overrides ? overrides.sampleAgeMillis! : this._sampleAgeMillis
        );
    }

    public static fromPlain(obj: {knownTokens: bigint; reportedCalls: bigint; unknownCalls: bigint; tokensPerSecond: number | undefined; sampleAgeMillis: bigint | undefined}): TokenRateWindow {
        return new TokenRateWindow(
            obj.knownTokens,
            obj.reportedCalls,
            obj.unknownCalls,
            obj.tokensPerSecond,
            obj.sampleAgeMillis
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return TokenRateWindow.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return TokenRateWindow.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#TokenRateWindow'
    public baboonTypeIdentifier() {
        return TokenRateWindow.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return TokenRateWindow.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return TokenRateWindow.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return TokenRateWindow.BaboonMinReaderVersions
    }
    public static jsonCodec(): TokenRateWindow_JsonCodec {
        return TokenRateWindow_JsonCodec.instance
    }
    public static binCodec(): TokenRateWindow_UEBACodec {
        return TokenRateWindow_UEBACodec.instance
    }
}

export class TokenRateWindow_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: TokenRateWindow): unknown {
        if (this !== TokenRateWindow_JsonCodec.lazyInstance.value) {
          return TokenRateWindow_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "knownTokens": value.knownTokens.toString(),
            "reportedCalls": value.reportedCalls.toString(),
            "unknownCalls": value.unknownCalls.toString(),
            "tokensPerSecond": value.tokensPerSecond === undefined ? null : value.tokensPerSecond,
            "sampleAgeMillis": value.sampleAgeMillis === undefined ? null : value.sampleAgeMillis.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): TokenRateWindow {
        if (this !== TokenRateWindow_JsonCodec .lazyInstance.value) {
            return TokenRateWindow_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new TokenRateWindow (
            BaboonJsonDecode.i64(obj["knownTokens"]),
            BaboonJsonDecode.i64(obj["reportedCalls"]),
            BaboonJsonDecode.i64(obj["unknownCalls"]),
            obj["tokensPerSecond"] === undefined || obj["tokensPerSecond"] === null ? undefined : obj["tokensPerSecond"] === undefined || obj["tokensPerSecond"] === null ? undefined : obj["tokensPerSecond"] as number,
            obj["sampleAgeMillis"] === undefined || obj["sampleAgeMillis"] === null ? undefined : obj["sampleAgeMillis"] === undefined || obj["sampleAgeMillis"] === null ? undefined : BaboonJsonDecode.i64(obj["sampleAgeMillis"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return TokenRateWindow_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return TokenRateWindow_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#TokenRateWindow'
    public baboonTypeIdentifier() {
        return TokenRateWindow_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TokenRateWindow_JsonCodec())
    public static get instance(): TokenRateWindow_JsonCodec {
        return TokenRateWindow_JsonCodec.lazyInstance.value
    }
}

export class TokenRateWindow_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: TokenRateWindow, writer: BaboonBinWriter): void {
        if (this !== TokenRateWindow_UEBACodec.lazyInstance.value) {
            TokenRateWindow_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.knownTokens);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.reportedCalls);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.unknownCalls);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.tokensPerSecond === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.tokensPerSecond);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.sampleAgeMillis === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.sampleAgeMillis);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI64(writer, value.knownTokens);
            BinTools.writeI64(writer, value.reportedCalls);
            BinTools.writeI64(writer, value.unknownCalls);
            if (value.tokensPerSecond === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.tokensPerSecond);
            }
            if (value.sampleAgeMillis === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.sampleAgeMillis);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): TokenRateWindow {
        if (this !== TokenRateWindow_UEBACodec .lazyInstance.value) {
            return TokenRateWindow_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const knownTokens = BinTools.readI64(reader);
        const reportedCalls = BinTools.readI64(reader);
        const unknownCalls = BinTools.readI64(reader);
        const tokensPerSecond = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        const sampleAgeMillis = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        return new TokenRateWindow(
            knownTokens,
            reportedCalls,
            unknownCalls,
            tokensPerSecond,
            sampleAgeMillis,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return TokenRateWindow_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return TokenRateWindow_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#TokenRateWindow'
    public baboonTypeIdentifier() {
        return TokenRateWindow_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TokenRateWindow_UEBACodec())
    public static get instance(): TokenRateWindow_UEBACodec {
        return TokenRateWindow_UEBACodec.lazyInstance.value
    }
}