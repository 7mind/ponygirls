import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class TotpPolicy implements BaboonGeneratedLatest {
    private readonly _algorithm: string;
    private readonly _digits: number;
    private readonly _period: number;
    private readonly _secretBytes: number;

    constructor(algorithm: string, digits: number, period: number, secretBytes: number) {
        this._algorithm = algorithm
        this._digits = digits
        this._period = period
        this._secretBytes = secretBytes
    }

    public get algorithm(): string {
        return this._algorithm;
    }
    public get digits(): number {
        return this._digits;
    }
    public get period(): number {
        return this._period;
    }
    public get secretBytes(): number {
        return this._secretBytes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            algorithm: this._algorithm,
            digits: this._digits,
            period: this._period,
            secretBytes: this._secretBytes
        };
    }

    public with(overrides: {algorithm?: string; digits?: number; period?: number; secretBytes?: number}): TotpPolicy {
        return new TotpPolicy(
            'algorithm' in overrides ? overrides.algorithm! : this._algorithm,
            'digits' in overrides ? overrides.digits! : this._digits,
            'period' in overrides ? overrides.period! : this._period,
            'secretBytes' in overrides ? overrides.secretBytes! : this._secretBytes
        );
    }

    public static fromPlain(obj: {algorithm: string; digits: number; period: number; secretBytes: number}): TotpPolicy {
        return new TotpPolicy(
            obj.algorithm,
            obj.digits,
            obj.period,
            obj.secretBytes
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return TotpPolicy.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return TotpPolicy.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#TotpPolicy'
    public baboonTypeIdentifier() {
        return TotpPolicy.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return TotpPolicy.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return TotpPolicy.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return TotpPolicy.BaboonMinReaderVersions
    }
    public static jsonCodec(): TotpPolicy_JsonCodec {
        return TotpPolicy_JsonCodec.instance
    }
    public static binCodec(): TotpPolicy_UEBACodec {
        return TotpPolicy_UEBACodec.instance
    }
}

export class TotpPolicy_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: TotpPolicy): unknown {
        if (this !== TotpPolicy_JsonCodec.lazyInstance.value) {
          return TotpPolicy_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "algorithm": value.algorithm,
            "digits": value.digits,
            "period": value.period,
            "secretBytes": value.secretBytes,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): TotpPolicy {
        if (this !== TotpPolicy_JsonCodec .lazyInstance.value) {
            return TotpPolicy_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new TotpPolicy (
            obj["algorithm"] as string,
            BaboonJsonDecode.i32(obj["digits"]),
            BaboonJsonDecode.i32(obj["period"]),
            BaboonJsonDecode.i32(obj["secretBytes"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return TotpPolicy_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return TotpPolicy_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#TotpPolicy'
    public baboonTypeIdentifier() {
        return TotpPolicy_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TotpPolicy_JsonCodec())
    public static get instance(): TotpPolicy_JsonCodec {
        return TotpPolicy_JsonCodec.lazyInstance.value
    }
}

export class TotpPolicy_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: TotpPolicy, writer: BaboonBinWriter): void {
        if (this !== TotpPolicy_UEBACodec.lazyInstance.value) {
            TotpPolicy_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.algorithm);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.digits);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.period);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.secretBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.algorithm);
            BinTools.writeI32(writer, value.digits);
            BinTools.writeI32(writer, value.period);
            BinTools.writeI32(writer, value.secretBytes);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): TotpPolicy {
        if (this !== TotpPolicy_UEBACodec .lazyInstance.value) {
            return TotpPolicy_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const algorithm = BinTools.readString(reader);
        const digits = BinTools.readI32(reader);
        const period = BinTools.readI32(reader);
        const secretBytes = BinTools.readI32(reader);
        return new TotpPolicy(
            algorithm,
            digits,
            period,
            secretBytes,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return TotpPolicy_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return TotpPolicy_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#TotpPolicy'
    public baboonTypeIdentifier() {
        return TotpPolicy_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TotpPolicy_UEBACodec())
    public static get instance(): TotpPolicy_UEBACodec {
        return TotpPolicy_UEBACodec.lazyInstance.value
    }
}