import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class IssueResetRequest implements BaboonGeneratedLatest {
    private readonly _currentPassword: string;

    constructor(currentPassword: string) {
        this._currentPassword = currentPassword
    }

    public get currentPassword(): string {
        return this._currentPassword;
    }

    public toJSON(): Record<string, unknown> {
        return {
            currentPassword: this._currentPassword
        };
    }

    public with(overrides: {currentPassword?: string}): IssueResetRequest {
        return new IssueResetRequest(
            'currentPassword' in overrides ? overrides.currentPassword! : this._currentPassword
        );
    }

    public static fromPlain(obj: {currentPassword: string}): IssueResetRequest {
        return new IssueResetRequest(
            obj.currentPassword
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IssueResetRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IssueResetRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IssueResetRequest'
    public baboonTypeIdentifier() {
        return IssueResetRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return IssueResetRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return IssueResetRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return IssueResetRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): IssueResetRequest_JsonCodec {
        return IssueResetRequest_JsonCodec.instance
    }
    public static binCodec(): IssueResetRequest_UEBACodec {
        return IssueResetRequest_UEBACodec.instance
    }
}

export class IssueResetRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IssueResetRequest): unknown {
        if (this !== IssueResetRequest_JsonCodec.lazyInstance.value) {
          return IssueResetRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "currentPassword": value.currentPassword,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IssueResetRequest {
        if (this !== IssueResetRequest_JsonCodec .lazyInstance.value) {
            return IssueResetRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IssueResetRequest (
            obj["currentPassword"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IssueResetRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IssueResetRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IssueResetRequest'
    public baboonTypeIdentifier() {
        return IssueResetRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IssueResetRequest_JsonCodec())
    public static get instance(): IssueResetRequest_JsonCodec {
        return IssueResetRequest_JsonCodec.lazyInstance.value
    }
}

export class IssueResetRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IssueResetRequest, writer: BaboonBinWriter): void {
        if (this !== IssueResetRequest_UEBACodec.lazyInstance.value) {
            IssueResetRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.currentPassword);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.currentPassword);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IssueResetRequest {
        if (this !== IssueResetRequest_UEBACodec .lazyInstance.value) {
            return IssueResetRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const currentPassword = BinTools.readString(reader);
        return new IssueResetRequest(
            currentPassword,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IssueResetRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IssueResetRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IssueResetRequest'
    public baboonTypeIdentifier() {
        return IssueResetRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IssueResetRequest_UEBACodec())
    public static get instance(): IssueResetRequest_UEBACodec {
        return IssueResetRequest_UEBACodec.lazyInstance.value
    }
}