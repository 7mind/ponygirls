import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class TotpStatus implements BaboonGeneratedLatest {
    private readonly _required: boolean;
    private readonly _state: string;

    constructor(required: boolean, state: string) {
        this._required = required
        this._state = state
    }

    public get required(): boolean {
        return this._required;
    }
    public get state(): string {
        return this._state;
    }

    public toJSON(): Record<string, unknown> {
        return {
            required: this._required,
            state: this._state
        };
    }

    public with(overrides: {required?: boolean; state?: string}): TotpStatus {
        return new TotpStatus(
            'required' in overrides ? overrides.required! : this._required,
            'state' in overrides ? overrides.state! : this._state
        );
    }

    public static fromPlain(obj: {required: boolean; state: string}): TotpStatus {
        return new TotpStatus(
            obj.required,
            obj.state
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return TotpStatus.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return TotpStatus.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#TotpStatus'
    public baboonTypeIdentifier() {
        return TotpStatus.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return TotpStatus.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return TotpStatus.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return TotpStatus.BaboonMinReaderVersions
    }
    public static jsonCodec(): TotpStatus_JsonCodec {
        return TotpStatus_JsonCodec.instance
    }
    public static binCodec(): TotpStatus_UEBACodec {
        return TotpStatus_UEBACodec.instance
    }
}

export class TotpStatus_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: TotpStatus): unknown {
        if (this !== TotpStatus_JsonCodec.lazyInstance.value) {
          return TotpStatus_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "required": value.required,
            "state": value.state,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): TotpStatus {
        if (this !== TotpStatus_JsonCodec .lazyInstance.value) {
            return TotpStatus_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new TotpStatus (
            obj["required"] as boolean,
            obj["state"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return TotpStatus_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return TotpStatus_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#TotpStatus'
    public baboonTypeIdentifier() {
        return TotpStatus_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TotpStatus_JsonCodec())
    public static get instance(): TotpStatus_JsonCodec {
        return TotpStatus_JsonCodec.lazyInstance.value
    }
}

export class TotpStatus_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: TotpStatus, writer: BaboonBinWriter): void {
        if (this !== TotpStatus_UEBACodec.lazyInstance.value) {
            TotpStatus_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.required);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.state);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeBool(writer, value.required);
            BinTools.writeString(writer, value.state);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): TotpStatus {
        if (this !== TotpStatus_UEBACodec .lazyInstance.value) {
            return TotpStatus_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const required = BinTools.readBool(reader);
        const state = BinTools.readString(reader);
        return new TotpStatus(
            required,
            state,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return TotpStatus_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return TotpStatus_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#TotpStatus'
    public baboonTypeIdentifier() {
        return TotpStatus_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TotpStatus_UEBACodec())
    public static get instance(): TotpStatus_UEBACodec {
        return TotpStatus_UEBACodec.lazyInstance.value
    }
}