import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class IssueTokenRequest implements BaboonGeneratedLatest {
    private readonly _name: string;
    private readonly _scopes: Array<string>;

    constructor(name: string, scopes: Array<string>) {
        this._name = name
        this._scopes = scopes
    }

    public get name(): string {
        return this._name;
    }
    public get scopes(): Array<string> {
        return this._scopes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            name: this._name,
            scopes: this._scopes
        };
    }

    public with(overrides: {name?: string; scopes?: Array<string>}): IssueTokenRequest {
        return new IssueTokenRequest(
            'name' in overrides ? overrides.name! : this._name,
            'scopes' in overrides ? overrides.scopes! : this._scopes
        );
    }

    public static fromPlain(obj: {name: string; scopes: Array<string>}): IssueTokenRequest {
        return new IssueTokenRequest(
            obj.name,
            obj.scopes
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IssueTokenRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IssueTokenRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IssueTokenRequest'
    public baboonTypeIdentifier() {
        return IssueTokenRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return IssueTokenRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return IssueTokenRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return IssueTokenRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): IssueTokenRequest_JsonCodec {
        return IssueTokenRequest_JsonCodec.instance
    }
    public static binCodec(): IssueTokenRequest_UEBACodec {
        return IssueTokenRequest_UEBACodec.instance
    }
}

export class IssueTokenRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IssueTokenRequest): unknown {
        if (this !== IssueTokenRequest_JsonCodec.lazyInstance.value) {
          return IssueTokenRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "name": value.name,
            "scopes": Array.from(value.scopes),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IssueTokenRequest {
        if (this !== IssueTokenRequest_JsonCodec .lazyInstance.value) {
            return IssueTokenRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IssueTokenRequest (
            obj["name"] as string,
            (obj["scopes"] as unknown[]).map(item => item as string),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IssueTokenRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IssueTokenRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IssueTokenRequest'
    public baboonTypeIdentifier() {
        return IssueTokenRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IssueTokenRequest_JsonCodec())
    public static get instance(): IssueTokenRequest_JsonCodec {
        return IssueTokenRequest_JsonCodec.lazyInstance.value
    }
}

export class IssueTokenRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IssueTokenRequest, writer: BaboonBinWriter): void {
        if (this !== IssueTokenRequest_UEBACodec.lazyInstance.value) {
            IssueTokenRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.name);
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
                BinTools.writeI32(buffer, Array.from(value.scopes).length);
            for (const item of value.scopes) {
                BinTools.writeString(buffer, item);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.name);
            BinTools.writeI32(writer, Array.from(value.scopes).length);
            for (const item of value.scopes) {
                BinTools.writeString(writer, item);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IssueTokenRequest {
        if (this !== IssueTokenRequest_UEBACodec .lazyInstance.value) {
            return IssueTokenRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const name = BinTools.readString(reader);
        const scopes = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        return new IssueTokenRequest(
            name,
            scopes,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IssueTokenRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IssueTokenRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IssueTokenRequest'
    public baboonTypeIdentifier() {
        return IssueTokenRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IssueTokenRequest_UEBACodec())
    public static get instance(): IssueTokenRequest_UEBACodec {
        return IssueTokenRequest_UEBACodec.lazyInstance.value
    }
}