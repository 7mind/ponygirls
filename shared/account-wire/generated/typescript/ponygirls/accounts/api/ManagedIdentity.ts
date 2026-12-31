import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {Declaration, Declaration_JsonCodec, Declaration_UEBACodec} from './Declaration.js'

export class ManagedIdentity implements BaboonGeneratedLatest {
    private readonly _provider: string;
    private readonly _scope: string | undefined;
    private readonly _subject: string;
    private readonly _login: string | undefined;
    private readonly _name: string | undefined;
    private readonly _email: string | undefined;
    private readonly _checkedAt: string | undefined;
    private readonly _outcome: string | undefined;
    private readonly _rule: string | undefined;
    private readonly _declaration: Declaration | undefined;

    constructor(provider: string, scope: string | undefined, subject: string, login: string | undefined, name: string | undefined, email: string | undefined, checkedAt: string | undefined, outcome: string | undefined, rule: string | undefined, declaration: Declaration | undefined) {
        this._provider = provider
        this._scope = scope
        this._subject = subject
        this._login = login
        this._name = name
        this._email = email
        this._checkedAt = checkedAt
        this._outcome = outcome
        this._rule = rule
        this._declaration = declaration
    }

    public get provider(): string {
        return this._provider;
    }
    public get scope(): string | undefined {
        return this._scope;
    }
    public get subject(): string {
        return this._subject;
    }
    public get login(): string | undefined {
        return this._login;
    }
    public get name(): string | undefined {
        return this._name;
    }
    public get email(): string | undefined {
        return this._email;
    }
    public get checkedAt(): string | undefined {
        return this._checkedAt;
    }
    public get outcome(): string | undefined {
        return this._outcome;
    }
    public get rule(): string | undefined {
        return this._rule;
    }
    public get declaration(): Declaration | undefined {
        return this._declaration;
    }

    public toJSON(): Record<string, unknown> {
        return {
            provider: this._provider,
            scope: this._scope !== undefined ? this._scope : undefined,
            subject: this._subject,
            login: this._login !== undefined ? this._login : undefined,
            name: this._name !== undefined ? this._name : undefined,
            email: this._email !== undefined ? this._email : undefined,
            checkedAt: this._checkedAt !== undefined ? this._checkedAt : undefined,
            outcome: this._outcome !== undefined ? this._outcome : undefined,
            rule: this._rule !== undefined ? this._rule : undefined,
            declaration: this._declaration !== undefined ? this._declaration : undefined
        };
    }

    public with(overrides: {provider?: string; scope?: string | undefined; subject?: string; login?: string | undefined; name?: string | undefined; email?: string | undefined; checkedAt?: string | undefined; outcome?: string | undefined; rule?: string | undefined; declaration?: Declaration | undefined}): ManagedIdentity {
        return new ManagedIdentity(
            'provider' in overrides ? overrides.provider! : this._provider,
            'scope' in overrides ? overrides.scope! : this._scope,
            'subject' in overrides ? overrides.subject! : this._subject,
            'login' in overrides ? overrides.login! : this._login,
            'name' in overrides ? overrides.name! : this._name,
            'email' in overrides ? overrides.email! : this._email,
            'checkedAt' in overrides ? overrides.checkedAt! : this._checkedAt,
            'outcome' in overrides ? overrides.outcome! : this._outcome,
            'rule' in overrides ? overrides.rule! : this._rule,
            'declaration' in overrides ? overrides.declaration! : this._declaration
        );
    }

    public static fromPlain(obj: {provider: string; scope: string | undefined; subject: string; login: string | undefined; name: string | undefined; email: string | undefined; checkedAt: string | undefined; outcome: string | undefined; rule: string | undefined; declaration: Declaration | undefined}): ManagedIdentity {
        return new ManagedIdentity(
            obj.provider,
            obj.scope,
            obj.subject,
            obj.login,
            obj.name,
            obj.email,
            obj.checkedAt,
            obj.outcome,
            obj.rule,
            obj.declaration
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManagedIdentity.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ManagedIdentity.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ManagedIdentity'
    public baboonTypeIdentifier() {
        return ManagedIdentity.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ManagedIdentity.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ManagedIdentity.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ManagedIdentity.BaboonMinReaderVersions
    }
    public static jsonCodec(): ManagedIdentity_JsonCodec {
        return ManagedIdentity_JsonCodec.instance
    }
    public static binCodec(): ManagedIdentity_UEBACodec {
        return ManagedIdentity_UEBACodec.instance
    }
}

export class ManagedIdentity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ManagedIdentity): unknown {
        if (this !== ManagedIdentity_JsonCodec.lazyInstance.value) {
          return ManagedIdentity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "provider": value.provider,
            "scope": value.scope === undefined ? null : value.scope,
            "subject": value.subject,
            "login": value.login === undefined ? null : value.login,
            "name": value.name === undefined ? null : value.name,
            "email": value.email === undefined ? null : value.email,
            "checkedAt": value.checkedAt === undefined ? null : value.checkedAt,
            "outcome": value.outcome === undefined ? null : value.outcome,
            "rule": value.rule === undefined ? null : value.rule,
            "declaration": value.declaration === undefined ? null : Declaration_JsonCodec.instance.encode(BaboonCodecContext.Default, value.declaration),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ManagedIdentity {
        if (this !== ManagedIdentity_JsonCodec .lazyInstance.value) {
            return ManagedIdentity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ManagedIdentity (
            obj["provider"] as string,
            obj["scope"] === undefined || obj["scope"] === null ? undefined : obj["scope"] === undefined || obj["scope"] === null ? undefined : obj["scope"] as string,
            obj["subject"] as string,
            obj["login"] === undefined || obj["login"] === null ? undefined : obj["login"] === undefined || obj["login"] === null ? undefined : obj["login"] as string,
            obj["name"] === undefined || obj["name"] === null ? undefined : obj["name"] === undefined || obj["name"] === null ? undefined : obj["name"] as string,
            obj["email"] === undefined || obj["email"] === null ? undefined : obj["email"] === undefined || obj["email"] === null ? undefined : obj["email"] as string,
            obj["checkedAt"] === undefined || obj["checkedAt"] === null ? undefined : obj["checkedAt"] === undefined || obj["checkedAt"] === null ? undefined : obj["checkedAt"] as string,
            obj["outcome"] === undefined || obj["outcome"] === null ? undefined : obj["outcome"] === undefined || obj["outcome"] === null ? undefined : obj["outcome"] as string,
            obj["rule"] === undefined || obj["rule"] === null ? undefined : obj["rule"] === undefined || obj["rule"] === null ? undefined : obj["rule"] as string,
            obj["declaration"] === undefined || obj["declaration"] === null ? undefined : obj["declaration"] === undefined || obj["declaration"] === null ? undefined : Declaration_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["declaration"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManagedIdentity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ManagedIdentity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ManagedIdentity'
    public baboonTypeIdentifier() {
        return ManagedIdentity_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManagedIdentity_JsonCodec())
    public static get instance(): ManagedIdentity_JsonCodec {
        return ManagedIdentity_JsonCodec.lazyInstance.value
    }
}

export class ManagedIdentity_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ManagedIdentity, writer: BaboonBinWriter): void {
        if (this !== ManagedIdentity_UEBACodec.lazyInstance.value) {
            ManagedIdentity_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                if (value.login === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.login);
            }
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
                if (value.name === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.name);
            }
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
                if (value.email === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.email);
            }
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
                if (value.checkedAt === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.checkedAt);
            }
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
                if (value.outcome === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.outcome);
            }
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
                if (value.rule === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.rule);
            }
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
                if (value.declaration === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Declaration_UEBACodec.instance.encode(ctx, value.declaration, buffer);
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
            if (value.scope === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.scope);
            }
            BinTools.writeString(writer, value.subject);
            if (value.login === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.login);
            }
            if (value.name === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.name);
            }
            if (value.email === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.email);
            }
            if (value.checkedAt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.checkedAt);
            }
            if (value.outcome === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.outcome);
            }
            if (value.rule === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.rule);
            }
            if (value.declaration === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Declaration_UEBACodec.instance.encode(ctx, value.declaration, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ManagedIdentity {
        if (this !== ManagedIdentity_UEBACodec .lazyInstance.value) {
            return ManagedIdentity_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 10);
        if (ctx.useIndices && indexCount !== 10) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const provider = BinTools.readString(reader);
        const scope = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const subject = BinTools.readString(reader);
        const login = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const name = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const email = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const checkedAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const outcome = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const rule = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const declaration = (!BinTools.readBool(reader) ? undefined : Declaration_UEBACodec.instance.decode(ctx, reader));
        return new ManagedIdentity(
            provider,
            scope,
            subject,
            login,
            name,
            email,
            checkedAt,
            outcome,
            rule,
            declaration,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ManagedIdentity_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return ManagedIdentity_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#ManagedIdentity'
    public baboonTypeIdentifier() {
        return ManagedIdentity_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ManagedIdentity_UEBACodec())
    public static get instance(): ManagedIdentity_UEBACodec {
        return ManagedIdentity_UEBACodec.lazyInstance.value
    }
}