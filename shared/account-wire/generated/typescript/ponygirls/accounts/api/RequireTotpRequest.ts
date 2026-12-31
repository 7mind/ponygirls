import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class RequireTotpRequest implements BaboonGeneratedLatest {
    private readonly _required: boolean;
    private readonly _totp: string;

    constructor(required: boolean, totp: string) {
        this._required = required
        this._totp = totp
    }

    public get required(): boolean {
        return this._required;
    }
    public get totp(): string {
        return this._totp;
    }

    public toJSON(): Record<string, unknown> {
        return {
            required: this._required,
            totp: this._totp
        };
    }

    public with(overrides: {required?: boolean; totp?: string}): RequireTotpRequest {
        return new RequireTotpRequest(
            'required' in overrides ? overrides.required! : this._required,
            'totp' in overrides ? overrides.totp! : this._totp
        );
    }

    public static fromPlain(obj: {required: boolean; totp: string}): RequireTotpRequest {
        return new RequireTotpRequest(
            obj.required,
            obj.totp
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RequireTotpRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return RequireTotpRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#RequireTotpRequest'
    public baboonTypeIdentifier() {
        return RequireTotpRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return RequireTotpRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return RequireTotpRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return RequireTotpRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): RequireTotpRequest_JsonCodec {
        return RequireTotpRequest_JsonCodec.instance
    }
    public static binCodec(): RequireTotpRequest_UEBACodec {
        return RequireTotpRequest_UEBACodec.instance
    }
}

export class RequireTotpRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RequireTotpRequest): unknown {
        if (this !== RequireTotpRequest_JsonCodec.lazyInstance.value) {
          return RequireTotpRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "required": value.required,
            "totp": value.totp,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RequireTotpRequest {
        if (this !== RequireTotpRequest_JsonCodec .lazyInstance.value) {
            return RequireTotpRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RequireTotpRequest (
            obj["required"] as boolean,
            obj["totp"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RequireTotpRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return RequireTotpRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#RequireTotpRequest'
    public baboonTypeIdentifier() {
        return RequireTotpRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RequireTotpRequest_JsonCodec())
    public static get instance(): RequireTotpRequest_JsonCodec {
        return RequireTotpRequest_JsonCodec.lazyInstance.value
    }
}

export class RequireTotpRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RequireTotpRequest, writer: BaboonBinWriter): void {
        if (this !== RequireTotpRequest_UEBACodec.lazyInstance.value) {
            RequireTotpRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.totp);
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
            BinTools.writeString(writer, value.totp);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RequireTotpRequest {
        if (this !== RequireTotpRequest_UEBACodec .lazyInstance.value) {
            return RequireTotpRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const required = BinTools.readBool(reader);
        const totp = BinTools.readString(reader);
        return new RequireTotpRequest(
            required,
            totp,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RequireTotpRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return RequireTotpRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#RequireTotpRequest'
    public baboonTypeIdentifier() {
        return RequireTotpRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RequireTotpRequest_UEBACodec())
    public static get instance(): RequireTotpRequest_UEBACodec {
        return RequireTotpRequest_UEBACodec.lazyInstance.value
    }
}