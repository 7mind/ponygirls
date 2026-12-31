import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class Declaration implements BaboonGeneratedLatest {
    private readonly _provider: string;
    private readonly _subject: string;
    private readonly _scope: string | undefined;

    constructor(provider: string, subject: string, scope: string | undefined) {
        this._provider = provider
        this._subject = subject
        this._scope = scope
    }

    public get provider(): string {
        return this._provider;
    }
    public get subject(): string {
        return this._subject;
    }
    public get scope(): string | undefined {
        return this._scope;
    }

    public toJSON(): Record<string, unknown> {
        return {
            provider: this._provider,
            subject: this._subject,
            scope: this._scope !== undefined ? this._scope : undefined
        };
    }

    public with(overrides: {provider?: string; subject?: string; scope?: string | undefined}): Declaration {
        return new Declaration(
            'provider' in overrides ? overrides.provider! : this._provider,
            'subject' in overrides ? overrides.subject! : this._subject,
            'scope' in overrides ? overrides.scope! : this._scope
        );
    }

    public static fromPlain(obj: {provider: string; subject: string; scope: string | undefined}): Declaration {
        return new Declaration(
            obj.provider,
            obj.subject,
            obj.scope
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Declaration.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Declaration.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Declaration'
    public baboonTypeIdentifier() {
        return Declaration.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Declaration.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Declaration.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Declaration.BaboonMinReaderVersions
    }
    public static jsonCodec(): Declaration_JsonCodec {
        return Declaration_JsonCodec.instance
    }
    public static binCodec(): Declaration_UEBACodec {
        return Declaration_UEBACodec.instance
    }
}

export class Declaration_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Declaration): unknown {
        if (this !== Declaration_JsonCodec.lazyInstance.value) {
          return Declaration_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "provider": value.provider,
            "subject": value.subject,
            "scope": value.scope === undefined ? null : value.scope,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Declaration {
        if (this !== Declaration_JsonCodec .lazyInstance.value) {
            return Declaration_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Declaration (
            obj["provider"] as string,
            obj["subject"] as string,
            obj["scope"] === undefined || obj["scope"] === null ? undefined : obj["scope"] === undefined || obj["scope"] === null ? undefined : obj["scope"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Declaration_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Declaration_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Declaration'
    public baboonTypeIdentifier() {
        return Declaration_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Declaration_JsonCodec())
    public static get instance(): Declaration_JsonCodec {
        return Declaration_JsonCodec.lazyInstance.value
    }
}

export class Declaration_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Declaration, writer: BaboonBinWriter): void {
        if (this !== Declaration_UEBACodec.lazyInstance.value) {
            Declaration_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.provider);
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
                BinTools.writeString(buffer, value.subject);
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
                if (value.scope === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.scope);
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
            BinTools.writeString(writer, value.provider);
            BinTools.writeString(writer, value.subject);
            if (value.scope === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.scope);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Declaration {
        if (this !== Declaration_UEBACodec .lazyInstance.value) {
            return Declaration_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const provider = BinTools.readString(reader);
        const subject = BinTools.readString(reader);
        const scope = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new Declaration(
            provider,
            subject,
            scope,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Declaration_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Declaration_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Declaration'
    public baboonTypeIdentifier() {
        return Declaration_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Declaration_UEBACodec())
    public static get instance(): Declaration_UEBACodec {
        return Declaration_UEBACodec.lazyInstance.value
    }
}