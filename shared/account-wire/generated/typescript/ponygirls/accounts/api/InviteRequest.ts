import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class InviteRequest implements BaboonGeneratedLatest {
    private readonly _username: string;

    constructor(username: string) {
        this._username = username
    }

    public get username(): string {
        return this._username;
    }

    public toJSON(): Record<string, unknown> {
        return {
            username: this._username
        };
    }

    public with(overrides: {username?: string}): InviteRequest {
        return new InviteRequest(
            'username' in overrides ? overrides.username! : this._username
        );
    }

    public static fromPlain(obj: {username: string}): InviteRequest {
        return new InviteRequest(
            obj.username
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return InviteRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return InviteRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#InviteRequest'
    public baboonTypeIdentifier() {
        return InviteRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return InviteRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return InviteRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return InviteRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): InviteRequest_JsonCodec {
        return InviteRequest_JsonCodec.instance
    }
    public static binCodec(): InviteRequest_UEBACodec {
        return InviteRequest_UEBACodec.instance
    }
}

export class InviteRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: InviteRequest): unknown {
        if (this !== InviteRequest_JsonCodec.lazyInstance.value) {
          return InviteRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "username": value.username,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): InviteRequest {
        if (this !== InviteRequest_JsonCodec .lazyInstance.value) {
            return InviteRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new InviteRequest (
            obj["username"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return InviteRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return InviteRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#InviteRequest'
    public baboonTypeIdentifier() {
        return InviteRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InviteRequest_JsonCodec())
    public static get instance(): InviteRequest_JsonCodec {
        return InviteRequest_JsonCodec.lazyInstance.value
    }
}

export class InviteRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: InviteRequest, writer: BaboonBinWriter): void {
        if (this !== InviteRequest_UEBACodec.lazyInstance.value) {
            InviteRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.username);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.username);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): InviteRequest {
        if (this !== InviteRequest_UEBACodec .lazyInstance.value) {
            return InviteRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const username = BinTools.readString(reader);
        return new InviteRequest(
            username,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return InviteRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return InviteRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#InviteRequest'
    public baboonTypeIdentifier() {
        return InviteRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InviteRequest_UEBACodec())
    public static get instance(): InviteRequest_UEBACodec {
        return InviteRequest_UEBACodec.lazyInstance.value
    }
}